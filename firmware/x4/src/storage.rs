//! The SD card, shared with the display on one SPI bus.
//!
//! Layout under `/sd/podcasts/`:
//!
//! - `config.txt`: Wi-Fi and other settings (see `podcast_core::config`)
//! - `subscriptions.opml` (Android app: Profile → Export OPML) or `feeds.txt`
//! - `cache/Fxxxxxxx/`: each podcast's episodes and show notes
//! - `crash.txt`: the last crash, sent to Sentry on the next refresh

use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context, Result};
use esp_idf_svc::fs::fatfs::Fatfs;
use esp_idf_svc::hal::gpio::OutputPin;
use esp_idf_svc::hal::sd::spi::SdSpiHostDriver;
use esp_idf_svc::hal::sd::{config::Configuration as SdConfig, SdCardDriver};
use esp_idf_svc::hal::spi::SpiDriver;
use esp_idf_svc::io::vfs::MountedFatfs;
use podcast_core::cache::{self, Index};
use podcast_core::opml::{self, Subscription};

pub const MOUNT: &str = "/sd";
pub const ROOT: &str = "/sd/podcasts";

pub type Mounted = MountedFatfs<Fatfs<SdCardDriver<SdSpiHostDriver<'static, &'static SpiDriver<'static>>>>>;

/// Mounts the card's FAT file system at [`MOUNT`].
pub fn mount(spi: &'static SpiDriver<'static>, cs: impl OutputPin + 'static) -> Result<Mounted> {
    let host = SdSpiHostDriver::new(
        spi,
        Some(cs),
        Option::<esp_idf_svc::hal::gpio::AnyIOPin>::None,
        Option::<esp_idf_svc::hal::gpio::AnyIOPin>::None,
        Option::<esp_idf_svc::hal::gpio::AnyIOPin>::None,
        None,
    )?;
    let mut config = SdConfig::new();
    config.speed_khz = 20_000;
    let card = SdCardDriver::new_spi(host, &config).context("no SD card")?;
    let fatfs = Fatfs::new_sdcard(0, card)?;
    let mounted = MountedFatfs::mount(fatfs, MOUNT, 4).context("SD card isn't FAT formatted")?;
    fs::create_dir_all(cache_root()).ok();
    Ok(mounted)
}

pub fn path(name: &str) -> PathBuf {
    Path::new(ROOT).join(name)
}

fn cache_root() -> PathBuf {
    path("cache")
}

pub fn feed_dir(feed_url: &str) -> PathBuf {
    cache_root().join(cache::feed_dir_name(feed_url))
}

pub fn read_text(p: &Path) -> Option<String> {
    fs::read(p).ok().map(|b| String::from_utf8_lossy(&b).into_owned())
}

/// The subscriptions: `subscriptions.opml` if present, else `feeds.txt`.
pub fn subscriptions() -> Vec<Subscription> {
    if let Some(xml) = read_text(&path("subscriptions.opml")) {
        let subs = opml::parse_opml(&xml);
        if !subs.is_empty() {
            return subs;
        }
    }
    read_text(&path("feeds.txt")).map(|t| opml::parse_feed_list(&t)).unwrap_or_default()
}

/// The cached episodes of a feed, if it has been fetched.
pub fn load_index(feed_url: &str) -> Option<Index> {
    Index::decode(&read_text(&feed_dir(feed_url).join("INDEX.TSV"))?)
}

pub fn load_notes(feed_url: &str, n: u16) -> Option<String> {
    read_text(&feed_dir(feed_url).join(cache::notes_file_name(n)))
}

/// A feed's new cache is written next to the old one and swapped in only when
/// complete, so a failed refresh keeps the old episodes.
pub struct CacheWriter {
    feed_url: String,
    tmp: PathBuf,
}

impl CacheWriter {
    pub fn new(feed_url: &str) -> Result<Self> {
        let tmp = cache_root().join("NEW");
        let _ = fs::remove_dir_all(&tmp);
        fs::create_dir_all(&tmp)?;
        Ok(Self { feed_url: feed_url.to_string(), tmp })
    }

    pub fn write_notes(&self, n: u16, notes: &str) -> std::io::Result<()> {
        fs::write(self.tmp.join(cache::notes_file_name(n)), notes)
    }

    pub fn commit(self, index: &Index) -> Result<()> {
        fs::write(self.tmp.join("INDEX.TSV"), index.encode())?;
        let dir = feed_dir(&self.feed_url);
        let _ = fs::remove_dir_all(&dir);
        fs::rename(&self.tmp, &dir).context("couldn't replace the cache")?;
        Ok(())
    }
}

/// Saves a crash message for the next refresh to report.
pub fn save_crash(message: &str) {
    let _ = fs::write(path("crash.txt"), message);
}

pub fn take_crash() -> Option<String> {
    let p = path("crash.txt");
    let text = read_text(&p)?;
    let _ = fs::remove_file(&p);
    Some(text).filter(|t| !t.trim().is_empty())
}
