//! `config.txt` on the SD card: `key = value` lines, `#` comments.
//!
//! ```text
//! wifi_ssid = Home
//! wifi_password = secret
//! max_episodes = 30          # per podcast, newest first
//! sentry = on                # off stops error and performance reports
//! sentry_dsn = https://…     # overrides the DSN built into the firmware
//! ```

/// Settings read from `config.txt`.
#[derive(Clone, Debug, PartialEq)]
pub struct Config {
    pub wifi_ssid: String,
    pub wifi_password: String,
    pub max_episodes: usize,
    pub sentry_enabled: bool,
    pub sentry_dsn: Option<String>,
    /// Fraction of feed refreshes sent to Sentry as performance traces.
    pub sentry_traces_sample_rate: f32,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            wifi_ssid: String::new(),
            wifi_password: String::new(),
            max_episodes: 30,
            sentry_enabled: true,
            sentry_dsn: None,
            sentry_traces_sample_rate: 1.0,
        }
    }
}

impl Config {
    pub fn parse(text: &str) -> Self {
        let mut c = Config::default();
        for line in text.lines() {
            let line = line.trim();
            if line.starts_with('#') {
                continue;
            }
            let Some((key, value)) = line.split_once('=') else { continue };
            // Allow trailing comments, but not inside the Wi-Fi password.
            let key = key.trim().to_ascii_lowercase();
            let value = if key == "wifi_password" {
                value.trim()
            } else {
                value.split(" #").next().unwrap_or("").trim()
            };
            match key.as_str() {
                "wifi_ssid" => c.wifi_ssid = value.to_string(),
                "wifi_password" => c.wifi_password = value.to_string(),
                "max_episodes" => {
                    if let Ok(n) = value.parse::<usize>() {
                        c.max_episodes = n.clamp(1, 200);
                    }
                }
                "sentry" => c.sentry_enabled = !matches!(value.to_ascii_lowercase().as_str(), "off" | "false" | "0" | "no"),
                "sentry_dsn" => c.sentry_dsn = Some(value.to_string()).filter(|v| !v.is_empty()),
                "sentry_traces_sample_rate" => {
                    if let Ok(r) = value.parse::<f32>() {
                        c.sentry_traces_sample_rate = r.clamp(0.0, 1.0);
                    }
                }
                _ => {}
            }
        }
        c
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_keys() {
        let c = Config::parse(
            "# comment\nwifi_ssid = Home Net\nwifi_password = p#ss #word\nmax_episodes = 500 # too many\nsentry = off\n",
        );
        assert_eq!(c.wifi_ssid, "Home Net");
        assert_eq!(c.wifi_password, "p#ss #word");
        assert_eq!(c.max_episodes, 200);
        assert!(!c.sentry_enabled);
    }

    #[test]
    fn defaults_keep_sentry_on() {
        let c = Config::parse("");
        assert!(c.sentry_enabled);
        assert_eq!(c.max_episodes, 30);
    }
}
