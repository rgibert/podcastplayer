//! Sentry error and performance reports, built by hand.
//!
//! There's no Sentry SDK for ESP-IDF Rust, so this builds the envelopes
//! (https://develop.sentry.dev/sdk/envelopes/) that the device POSTs to the
//! project's envelope endpoint. Reports are on unless `sentry = off` is in
//! `config.txt`, and need a DSN (built in via `SENTRY_DSN`, or `sentry_dsn`).

use serde_json::{json, Map, Value};

pub const CLIENT: &str = concat!("podcastplayer-x4/", env!("CARGO_PKG_VERSION"));

/// A parsed DSN: `https://<key>@<host>/<project>`.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Dsn {
    pub scheme: String,
    pub public_key: String,
    pub host: String,
    pub project_id: String,
    raw: String,
}

impl Dsn {
    pub fn parse(dsn: &str) -> Option<Dsn> {
        let dsn = dsn.trim();
        let (scheme, rest) = dsn.split_once("://")?;
        if scheme != "https" && scheme != "http" {
            return None;
        }
        let (key, rest) = rest.split_once('@')?;
        let key = key.split(':').next()?; // drop a legacy secret key
        let (host, path) = rest.split_once('/')?;
        let project_id = path.trim_end_matches('/').rsplit('/').next()?;
        let path_prefix = path.trim_end_matches('/').strip_suffix(project_id)?.trim_end_matches('/');
        if key.is_empty() || host.is_empty() || project_id.is_empty() || !project_id.chars().all(|c| c.is_ascii_digit()) {
            return None;
        }
        let host = if path_prefix.is_empty() { host.to_string() } else { format!("{host}/{path_prefix}") };
        Some(Dsn {
            scheme: scheme.into(),
            public_key: key.into(),
            host,
            project_id: project_id.into(),
            raw: dsn.into(),
        })
    }

    pub fn envelope_url(&self) -> String {
        format!("{}://{}/api/{}/envelope/", self.scheme, self.host, self.project_id)
    }

    pub fn auth_header(&self) -> String {
        format!("Sentry sentry_version=7, sentry_client={CLIENT}, sentry_key={}", self.public_key)
    }
}

/// What every report carries.
#[derive(Clone, Debug)]
pub struct Scope {
    pub release: String,
    pub environment: String,
    /// Extra tags, such as the free heap.
    pub tags: Vec<(String, String)>,
}

impl Scope {
    fn apply(&self, event: &mut Map<String, Value>) {
        event.insert("platform".into(), json!("native"));
        event.insert("release".into(), json!(self.release));
        event.insert("environment".into(), json!(self.environment));
        let mut tags = Map::new();
        tags.insert("device".into(), json!("xteink-x4"));
        for (k, v) in &self.tags {
            tags.insert(k.clone(), json!(v));
        }
        event.insert("tags".into(), Value::Object(tags));
        event.insert(
            "contexts".into(),
            json!({ "device": { "family": "Xteink X4", "arch": "riscv32" }, "os": { "name": "ESP-IDF" } }),
        );
        event.insert("sdk".into(), json!({ "name": "podcastplayer-x4", "version": env!("CARGO_PKG_VERSION") }));
    }
}

/// 32 lowercase hex digits, from 128 random bits.
pub fn event_id(random: u128) -> String {
    format!("{random:032x}")
}

/// 16 hex digits, from 64 random bits.
pub fn span_id(random: u64) -> String {
    format!("{random:016x}")
}

/// An error event. `timestamp` is Unix seconds, or `None` when the clock isn't set
/// (Sentry then uses the time it was received).
pub fn error_event(
    scope: &Scope,
    id: &str,
    timestamp: Option<f64>,
    kind: &str,
    message: &str,
    feature: &str,
) -> String {
    let mut event = Map::new();
    event.insert("event_id".into(), json!(id));
    if let Some(ts) = timestamp {
        event.insert("timestamp".into(), json!(ts));
    }
    event.insert("level".into(), json!("error"));
    scope.apply(&mut event);
    if let Some(Value::Object(tags)) = event.get_mut("tags") {
        tags.insert("feature".into(), json!(feature));
    }
    event.insert("exception".into(), json!({ "values": [{ "type": kind, "value": message }] }));
    envelope(id, "event", &Value::Object(event))
}

/// A timed operation inside a transaction.
#[derive(Clone, Debug)]
pub struct Span {
    pub op: String,
    pub description: String,
    pub start: f64,
    pub end: f64,
    pub ok: bool,
}

/// A performance transaction with its spans. Times are Unix seconds.
#[allow(clippy::too_many_arguments)]
pub fn transaction(
    scope: &Scope,
    id: &str,
    trace_id: &str,
    root_span_id: &str,
    span_ids: &[String],
    name: &str,
    op: &str,
    start: f64,
    end: f64,
    spans: &[Span],
) -> String {
    let spans: Vec<Value> = spans
        .iter()
        .zip(span_ids)
        .map(|(s, sid)| {
            json!({
                "span_id": sid,
                "parent_span_id": root_span_id,
                "trace_id": trace_id,
                "op": s.op,
                "description": s.description,
                "start_timestamp": s.start,
                "timestamp": s.end,
                "status": if s.ok { "ok" } else { "internal_error" },
            })
        })
        .collect();
    let mut event = Map::new();
    event.insert("event_id".into(), json!(id));
    event.insert("type".into(), json!("transaction"));
    event.insert("transaction".into(), json!(name));
    event.insert("start_timestamp".into(), json!(start));
    event.insert("timestamp".into(), json!(end));
    scope.apply(&mut event);
    if let Some(Value::Object(contexts)) = event.get_mut("contexts") {
        contexts.insert(
            "trace".into(),
            json!({ "trace_id": trace_id, "span_id": root_span_id, "op": op, "status": "ok" }),
        );
    }
    event.insert("spans".into(), Value::Array(spans));
    envelope(id, "transaction", &Value::Object(event))
}

fn envelope(id: &str, kind: &str, payload: &Value) -> String {
    let body = payload.to_string();
    let header = json!({ "event_id": id });
    let item = json!({ "type": kind, "length": body.len() });
    format!("{header}\n{item}\n{body}\n")
}

/// Strips query strings and credentials from a URL before it goes into a report.
pub fn redact_url(url: &str) -> String {
    let no_query = url.split(['?', '#']).next().unwrap_or("");
    match no_query.split_once("://") {
        Some((scheme, rest)) => {
            let rest = rest.split_once('@').map_or(rest, |(_, host)| host);
            format!("{scheme}://{rest}")
        }
        None => no_query.to_string(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn scope() -> Scope {
        Scope { release: "podcastplayer-x4@0.1.0".into(), environment: "release".into(), tags: vec![] }
    }

    #[test]
    fn parses_dsn() {
        let dsn = Dsn::parse("https://abc123@o42.ingest.sentry.io/4507").unwrap();
        assert_eq!(dsn.envelope_url(), "https://o42.ingest.sentry.io/api/4507/envelope/");
        assert!(dsn.auth_header().contains("sentry_key=abc123"));
        let with_path = Dsn::parse("https://k@example.com/sentry/7").unwrap();
        assert_eq!(with_path.envelope_url(), "https://example.com/sentry/api/7/envelope/");
        assert!(Dsn::parse("").is_none());
        assert!(Dsn::parse("https://example.com/7").is_none());
    }

    #[test]
    fn builds_error_envelope() {
        let id = event_id(0xabc);
        let env = error_event(&scope(), &id, None, "HttpError", "HTTP 500", "feed_refresh");
        let lines: Vec<&str> = env.lines().collect();
        assert_eq!(lines.len(), 3);
        let item: Value = serde_json::from_str(lines[1]).unwrap();
        assert_eq!(item["type"], "event");
        assert_eq!(item["length"], lines[2].len());
        let event: Value = serde_json::from_str(lines[2]).unwrap();
        assert_eq!(event["event_id"], id);
        assert_eq!(event["exception"]["values"][0]["value"], "HTTP 500");
        assert_eq!(event["tags"]["feature"], "feed_refresh");
        assert!(event.get("timestamp").is_none());
    }

    #[test]
    fn builds_transaction() {
        let spans = vec![Span { op: "http.client".into(), description: "GET x".into(), start: 1.0, end: 2.0, ok: false }];
        let env = transaction(
            &scope(),
            &event_id(1),
            &event_id(2),
            &span_id(3),
            &[span_id(4)],
            "feeds.refresh",
            "task",
            1.0,
            3.0,
            &spans,
        );
        let event: Value = serde_json::from_str(env.lines().nth(2).unwrap()).unwrap();
        assert_eq!(event["type"], "transaction");
        assert_eq!(event["spans"][0]["status"], "internal_error");
        assert_eq!(event["spans"][0]["parent_span_id"], span_id(3));
        assert_eq!(event["contexts"]["trace"]["trace_id"], event_id(2));
    }

    #[test]
    fn redacts_urls() {
        assert_eq!(redact_url("https://user:pw@example.com/feed?token=x"), "https://example.com/feed");
    }
}
