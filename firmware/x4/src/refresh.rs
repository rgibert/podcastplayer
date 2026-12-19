//! Fetches every subscribed feed into the SD card cache.

use std::io::BufReader;

use podcast_core::cache::{Entry, Index};
use podcast_core::config::Config;
use podcast_core::feed::{self, FeedError, Limits};
use podcast_core::opml::Subscription;
use podcast_core::sentry::{redact_url, Span};

use crate::net::{self, HttpStatus};
use crate::reporting::Reporter;
use crate::storage::{self, CacheWriter};

/// Result of a refresh.
pub struct Outcome {
    pub updated: usize,
    /// Podcast title (or URL) and why it failed.
    pub failed: Vec<(String, String)>,
}

/// Why one feed failed, and whether it's worth a Sentry report: network and
/// server problems aren't bugs in the firmware, parsing and SD errors may be.
struct Failure {
    message: String,
    report: Option<&'static str>,
}

pub fn refresh_all(
    subs: &[Subscription],
    config: &Config,
    reporter: &Reporter,
    mut progress: impl FnMut(usize, usize, &str),
) -> Outcome {
    let start = net::now_unix().unwrap_or(0.0);
    let mut spans = Vec::with_capacity(subs.len());
    let mut outcome = Outcome { updated: 0, failed: vec![] };
    let limits = Limits { max_items: config.max_episodes, ..Limits::default() };

    for (i, sub) in subs.iter().enumerate() {
        let name = if sub.title.is_empty() { sub.feed_url.as_str() } else { sub.title.as_str() };
        progress(i, subs.len(), name);
        let span_start = net::now_unix().unwrap_or(0.0);
        let result = refresh_one(sub, limits);
        spans.push(Span {
            op: "feed.refresh".into(),
            description: redact_url(&sub.feed_url),
            start: span_start,
            end: net::now_unix().unwrap_or(0.0),
            ok: result.is_ok(),
        });
        match result {
            Ok(()) => outcome.updated += 1,
            Err(f) => {
                log::warn!("{}: {}", sub.feed_url, f.message);
                if let Some(kind) = f.report {
                    reporter.error(kind, &format!("{} ({})", f.message, redact_url(&sub.feed_url)), "feed_refresh");
                }
                outcome.failed.push((name.to_string(), f.message));
            }
        }
    }
    let end = net::now_unix().unwrap_or(0.0);
    reporter.transaction("feeds.refresh", "task", start, end, &spans);
    outcome
}

fn refresh_one(sub: &Subscription, limits: Limits) -> Result<(), Failure> {
    let body = net::get(&sub.feed_url).map_err(|e| Failure {
        message: match e.downcast_ref::<HttpStatus>() {
            Some(s) => s.to_string(),
            None => format!("Couldn't connect ({e})"),
        },
        report: None,
    })?;
    let writer = CacheWriter::new(&sub.feed_url)
        .map_err(|e| Failure { message: format!("SD card: {e}"), report: Some("StorageError") })?;
    let mut entries = Vec::new();
    let reader = BufReader::with_capacity(4096, body);
    let channel = feed::parse(reader, limits, |item| {
        let n = entries.len() as u16;
        writer.write_notes(n, &item.notes).map_err(|e| format!("SD card: {e}"))?;
        entries.push(Entry { n, published: item.published, duration_secs: item.duration_secs, title: item.title });
        Ok(())
    })
    .map_err(|e| match e {
        FeedError::NotAFeed => Failure { message: "Not a podcast feed".into(), report: None },
        FeedError::Io(m) => Failure { message: format!("Download failed ({m})"), report: None },
        FeedError::Xml(m) => Failure { message: format!("Couldn't read the feed ({m})"), report: Some("FeedParseError") },
        FeedError::Callback(m) => Failure { message: m, report: Some("StorageError") },
    })?;
    let mut index = Index {
        title: if channel.title.is_empty() { sub.title.clone() } else { channel.title },
        author: channel.author,
        updated: net::now_unix().unwrap_or(0.0) as i64,
        entries,
    };
    index.sort();
    writer
        .commit(&index)
        .map_err(|e| Failure { message: format!("SD card: {e}"), report: Some("StorageError") })?;
    Ok(())
}

/// Sends a crash saved by the panic hook, if there is one.
pub fn report_saved_crash(reporter: &Reporter) {
    if let Some(crash) = storage::take_crash() {
        reporter.error("Panic", crash.trim(), "crash");
    }
}
