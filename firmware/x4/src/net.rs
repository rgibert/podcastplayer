//! Wi-Fi, the clock (SNTP) and HTTPS.

use std::io;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use anyhow::{anyhow, bail, Context, Result};
use esp_idf_svc::eventloop::EspSystemEventLoop;
use esp_idf_svc::hal::modem::Modem;
use esp_idf_svc::http::client::{Configuration as HttpConfig, EspHttpConnection, FollowRedirectsPolicy};
use esp_idf_svc::http::Method;
use esp_idf_svc::nvs::EspDefaultNvsPartition;
use esp_idf_svc::sntp::{EspSntp, SyncStatus};
use esp_idf_svc::wifi::{AuthMethod, BlockingWifi, ClientConfiguration, Configuration, EspWifi};

pub const USER_AGENT: &str =
    concat!("PodcastPlayerX4/", env!("CARGO_PKG_VERSION"), " (Xteink X4; +https://github.com/rgibert/podcastplayer)");

pub struct Net {
    wifi: BlockingWifi<EspWifi<'static>>,
    sntp: Option<EspSntp<'static>>,
}

impl Net {
    pub fn new(modem: Modem<'static>, sysloop: EspSystemEventLoop, nvs: EspDefaultNvsPartition) -> Result<Self> {
        let wifi = BlockingWifi::wrap(EspWifi::new(modem, sysloop.clone(), Some(nvs))?, sysloop)?;
        Ok(Self { wifi, sntp: None })
    }

    /// Joins the network and starts setting the clock. Blocks until there's an IP address.
    pub fn connect(&mut self, ssid: &str, password: &str) -> Result<()> {
        if ssid.is_empty() {
            bail!("No Wi-Fi network set: add wifi_ssid to config.txt");
        }
        let conf = Configuration::Client(ClientConfiguration {
            ssid: ssid.try_into().map_err(|_| anyhow!("wifi_ssid is longer than 32 bytes"))?,
            password: password.try_into().map_err(|_| anyhow!("wifi_password is longer than 64 bytes"))?,
            auth_method: if password.is_empty() { AuthMethod::None } else { AuthMethod::WPA2Personal },
            ..Default::default()
        });
        self.wifi.set_configuration(&conf)?;
        if !self.wifi.is_started()? {
            self.wifi.start()?;
        }
        let mut last = None;
        // A couple of tries: the first association often times out after waking.
        for attempt in 1..=3 {
            match self.wifi.connect().and_then(|_| self.wifi.wait_netif_up()) {
                Ok(()) => {
                    last = None;
                    break;
                }
                Err(e) => {
                    log::warn!("Wi-Fi attempt {attempt} failed: {e}");
                    let _ = self.wifi.disconnect();
                    last = Some(e);
                }
            }
        }
        if let Some(e) = last {
            return Err(anyhow!("Couldn't join \"{ssid}\" ({e})"));
        }
        if self.sntp.is_none() {
            self.sntp = Some(EspSntp::new_default()?);
        }
        Ok(())
    }

    /// Waits up to `timeout` for the clock to be set; returns whether it is.
    pub fn wait_for_time(&self, timeout: Duration) -> bool {
        let start = Instant::now();
        while start.elapsed() < timeout {
            if clock_is_set() || self.sntp.as_ref().is_some_and(|s| s.get_sync_status() == SyncStatus::Completed) {
                return true;
            }
            std::thread::sleep(Duration::from_millis(100));
        }
        clock_is_set()
    }

    pub fn disconnect(&mut self) {
        self.sntp = None;
        let _ = self.wifi.disconnect();
        let _ = self.wifi.stop();
    }
}

/// Unix seconds, or `None` before the clock has been set.
pub fn now_unix() -> Option<f64> {
    let t = SystemTime::now().duration_since(UNIX_EPOCH).ok()?.as_secs_f64();
    // Before SNTP the clock starts at 1970.
    (t > 1_700_000_000.0).then_some(t)
}

fn clock_is_set() -> bool {
    now_unix().is_some()
}

fn connection() -> Result<EspHttpConnection> {
    Ok(EspHttpConnection::new(&HttpConfig {
        // Room for long response headers (CDNs, cookies).
        buffer_size: Some(8192),
        buffer_size_tx: Some(1024),
        timeout: Some(Duration::from_secs(20)),
        follow_redirects_policy: FollowRedirectsPolicy::FollowAll,
        crt_bundle_attach: Some(esp_idf_svc::sys::esp_crt_bundle_attach),
        ..Default::default()
    })?)
}

/// An HTTP status other than 2xx.
#[derive(Debug)]
pub struct HttpStatus(pub u16);

impl std::fmt::Display for HttpStatus {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "HTTP {}", self.0)
    }
}

impl std::error::Error for HttpStatus {}

/// A response body being read.
pub struct Body {
    conn: EspHttpConnection,
}

impl io::Read for Body {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.conn.read(buf).map_err(|e| io::Error::other(e.to_string()))
    }
}

/// Starts a GET and returns the body for streaming. Fails on non-2xx.
pub fn get(url: &str) -> Result<Body> {
    let mut conn = connection()?;
    let headers = [("User-Agent", USER_AGENT), ("Accept", "application/rss+xml, application/xml;q=0.9, */*;q=0.5")];
    conn.initiate_request(Method::Get, url, &headers).context("request")?;
    conn.initiate_response().context("response")?;
    let status = conn.status();
    if !(200..300).contains(&status) {
        return Err(HttpStatus(status).into());
    }
    Ok(Body { conn })
}

/// POSTs `body` and returns the status.
pub fn post(url: &str, headers: &[(&str, &str)], body: &[u8]) -> Result<u16> {
    let mut conn = connection()?;
    let len = body.len().to_string();
    let mut all: Vec<(&str, &str)> = vec![("User-Agent", USER_AGENT), ("Content-Length", &len)];
    all.extend_from_slice(headers);
    conn.initiate_request(Method::Post, url, &all)?;
    let mut written = 0;
    while written < body.len() {
        written += conn.write(&body[written..])?;
    }
    conn.initiate_response()?;
    Ok(conn.status())
}
