//! Sentry error and performance monitoring.
//!
//! On by default when the firmware has a DSN (from `SENTRY_DSN` at build
//! time, or `sentry_dsn` in config.txt). `sentry = off` in config.txt turns
//! it off. Reports only go out while Wi-Fi is up during a refresh; a crash is
//! saved to the SD card and sent on the next refresh.

use podcast_core::config::Config;
use podcast_core::sentry::{self, Dsn, Scope, Span};

use crate::net;

/// DSN built into the firmware.
const BUILT_IN_DSN: Option<&str> = option_env!("SENTRY_DSN");

pub struct Reporter {
    dsn: Option<Dsn>,
    traces_sample_rate: f32,
}

fn random_u128() -> u128 {
    let mut b = [0u8; 16];
    unsafe { esp_idf_svc::sys::esp_fill_random(b.as_mut_ptr().cast(), b.len()) };
    u128::from_le_bytes(b)
}

fn release() -> String {
    format!("podcastplayer-x4@{}", option_env!("APP_VERSION").unwrap_or(env!("CARGO_PKG_VERSION")))
}

fn scope() -> Scope {
    let free_heap = unsafe { esp_idf_svc::sys::esp_get_free_heap_size() };
    Scope {
        release: release(),
        environment: if cfg!(debug_assertions) { "debug" } else { "release" }.into(),
        tags: vec![("free_heap".into(), free_heap.to_string())],
    }
}

impl Reporter {
    pub fn new(config: &Config) -> Self {
        let dsn = config
            .sentry_enabled
            .then(|| config.sentry_dsn.as_deref().or(BUILT_IN_DSN))
            .flatten()
            .and_then(Dsn::parse);
        Self { dsn, traces_sample_rate: config.sentry_traces_sample_rate }
    }

    pub fn enabled(&self) -> bool {
        self.dsn.is_some()
    }

    fn send(&self, envelope: &str) {
        let Some(dsn) = &self.dsn else { return };
        let auth = dsn.auth_header();
        let headers = [("Content-Type", "application/x-sentry-envelope"), ("X-Sentry-Auth", auth.as_str())];
        match net::post(&dsn.envelope_url(), &headers, envelope.as_bytes()) {
            Ok(s) if (200..300).contains(&s) => {}
            Ok(s) => log::warn!("Sentry answered HTTP {s}"),
            Err(e) => log::warn!("Couldn't reach Sentry: {e}"),
        }
    }

    /// Reports an error. `feature` says where it happened.
    pub fn error(&self, kind: &str, message: &str, feature: &str) {
        if !self.enabled() {
            return;
        }
        let id = sentry::event_id(random_u128());
        self.send(&sentry::error_event(&scope(), &id, net::now_unix(), kind, message, feature));
    }

    /// Sends a transaction, if the clock is set and it's sampled in.
    pub fn transaction(&self, name: &str, op: &str, start: f64, end: f64, spans: &[Span]) {
        if !self.enabled() || start <= 0.0 {
            return;
        }
        let sample = (random_u128() as u32) as f32 / u32::MAX as f32;
        if sample >= self.traces_sample_rate {
            return;
        }
        let span_ids: Vec<String> = spans.iter().map(|_| sentry::span_id(random_u128() as u64)).collect();
        let envelope = sentry::transaction(
            &scope(),
            &sentry::event_id(random_u128()),
            &sentry::event_id(random_u128()),
            &sentry::span_id(random_u128() as u64),
            &span_ids,
            name,
            op,
            start,
            end,
            spans,
        );
        self.send(&envelope);
    }
}

/// Saves panics to the SD card; they're reported on the next refresh.
pub fn install_panic_hook() {
    let default = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        let location = info.location().map(|l| format!(" at {}:{}", l.file(), l.line())).unwrap_or_default();
        let payload = info
            .payload()
            .downcast_ref::<&str>()
            .map(|s| s.to_string())
            .or_else(|| info.payload().downcast_ref::<String>().cloned())
            .unwrap_or_else(|| "panic".into());
        crate::storage::save_crash(&format!("{payload}{location}"));
        default(info);
    }));
}
