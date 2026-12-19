//! Podcast companion firmware for the Xteink X4 (ESP32-C3, 4.3" E Ink).
//!
//! The X4 has no audio output, so this doesn't play episodes. It keeps your
//! podcasts' episode lists and show notes on the SD card, refreshed over
//! Wi-Fi, so you can browse what's new and read show notes on E Ink.

mod app;
mod display;
mod input;
mod net;
mod refresh;
mod reporting;
mod storage;
mod ui;

use std::time::{Duration, Instant};

use anyhow::Result;
use esp_idf_svc::eventloop::EspSystemEventLoop;
use esp_idf_svc::hal::delay::FreeRtos;
use esp_idf_svc::hal::gpio::{PinDriver, Pull};
use esp_idf_svc::hal::peripherals::Peripherals;
use esp_idf_svc::hal::spi::config::{Config as SpiConfig, DriverConfig};
use esp_idf_svc::hal::spi::{Dma, SpiDeviceDriver, SpiDriver};
use esp_idf_svc::hal::units::FromValueType;
use esp_idf_svc::nvs::EspDefaultNvsPartition;
use esp_idf_svc::sys;
use podcast_core::config::Config;

use app::{Action, App};
use display::{Frame, Refresh, Ssd1677};
use input::{Buttons, POLL_MS};
use net::Net;
use reporting::Reporter;

/// Sleep after this long without a button press.
const IDLE_SLEEP: Duration = Duration::from_secs(10 * 60);
/// A full (flashing) refresh after this many fast ones clears ghosting.
const FAST_REFRESHES_BEFORE_FULL: u32 = 10;

/// The X4's GPIO13 gates the battery: high keeps the device on, low turns it off.
const POWER_LATCH_GPIO: i32 = 13;
const POWER_BUTTON_GPIO: i32 = 3;

struct Screen {
    display: Ssd1677<'static>,
    frame: Frame,
    fast_count: u32,
}

impl Screen {
    fn show(&mut self) {
        let refresh = if self.fast_count == 0 || self.fast_count >= FAST_REFRESHES_BEFORE_FULL {
            self.fast_count = 1;
            Refresh::Full
        } else {
            self.fast_count += 1;
            Refresh::Fast
        };
        if let Err(e) = self.display.show(&self.frame.buffer, refresh) {
            log::error!("display: {e}");
        }
    }

    fn message(&mut self, title: &str, body: &str) {
        ui::message(&mut self.frame, title, body);
        self.show();
    }
}

fn main() -> Result<()> {
    sys::link_patches();
    esp_idf_svc::log::EspLogger::initialize_default();
    log::info!("Podcast Player for Xteink X4 {}", env!("CARGO_PKG_VERSION"));

    let p = Peripherals::take()?;

    // Keep the battery switched on (some X4 revisions need this).
    let mut latch = PinDriver::output(p.pins.gpio13)?;
    latch.set_high()?;
    std::mem::forget(latch);

    // The display and the SD card share one SPI bus.
    let spi: &'static SpiDriver<'static> = Box::leak(Box::new(SpiDriver::new(
        p.spi2,
        p.pins.gpio8,
        p.pins.gpio10,
        Some(p.pins.gpio7),
        &DriverConfig::new().dma(Dma::Auto(4096)),
    )?));
    let display_spi = SpiDeviceDriver::new(spi, Some(p.pins.gpio21), &SpiConfig::new().baudrate(16.MHz().into()))?;
    let display = Ssd1677::new(
        display_spi,
        PinDriver::output(p.pins.gpio4)?,
        PinDriver::output(p.pins.gpio5)?,
        PinDriver::input(p.pins.gpio6, Pull::Floating)?,
    );
    let mut screen = Screen { display, frame: Frame::new(), fast_count: 0 };
    let mut buttons = Buttons::new(p.adc1, p.pins.gpio1, p.pins.gpio2, p.pins.gpio3)?;

    // Don't count the press that turned the device on.
    wait_for_power_release(&buttons);

    let _sd = match storage::mount(spi, p.pins.gpio12) {
        Ok(sd) => sd,
        Err(e) => {
            log::error!("SD card: {e:#}");
            screen.message(
                "No SD card",
                &format!("Insert a FAT-formatted SD card with a podcasts folder, then press the power button.\n\n({e:#})"),
            );
            wait_for_any_press(&mut buttons);
            sleep(&mut screen, &buttons);
        }
    };
    reporting::install_panic_hook();

    let config = Config::parse(&storage::read_text(&storage::path("config.txt")).unwrap_or_default());
    let reporter = Reporter::new(&config);
    log::info!("Sentry {}", if reporter.enabled() { "on" } else { "off" });

    let subs = storage::subscriptions();
    if subs.is_empty() {
        screen.message(
            "Set up",
            "No podcasts found.\n\nOn the SD card, create a folder named podcasts and put in it:\n\n\
             - subscriptions.opml (in the Android app: Profile, Export OPML), or feeds.txt with one feed URL per line\n\
             - config.txt with:\n  wifi_ssid = your network\n  wifi_password = its password\n\n\
             Then press the power button.",
        );
        wait_for_any_press(&mut buttons);
        sleep(&mut screen, &buttons);
    }

    let sysloop = EspSystemEventLoop::take()?;
    let nvs = EspDefaultNvsPartition::take()?;
    let mut net = Net::new(p.modem, sysloop, nvs)?;
    let mut app = App::new(subs, !config.wifi_ssid.is_empty());

    app.draw(&mut screen.frame);
    screen.show();
    let mut last_press = Instant::now();
    loop {
        FreeRtos::delay_ms(POLL_MS);
        let Some(press) = buttons.poll() else {
            if last_press.elapsed() > IDLE_SLEEP {
                sleep(&mut screen, &buttons);
            }
            continue;
        };
        match app.handle(press) {
            Action::None => {}
            Action::Redraw => {
                app.draw(&mut screen.frame);
                screen.show();
            }
            Action::Refresh => {
                run_refresh(&mut app, &mut net, &config, &reporter, &mut screen, &mut buttons);
                app.draw(&mut screen.frame);
                screen.show();
            }
            Action::Sleep => sleep(&mut screen, &buttons),
        }
        // A refresh can take minutes: count idle time from when it ended.
        last_press = Instant::now();
        if let Err(e) = screen.display.power_off() {
            log::warn!("display power off: {e}");
        }
    }
}

fn run_refresh(app: &mut App, net: &mut Net, config: &Config, reporter: &Reporter, screen: &mut Screen, buttons: &mut Buttons) {
    if !app.can_refresh {
        screen.message("No Wi-Fi", "Add wifi_ssid and wifi_password to podcasts/config.txt on the SD card.");
        wait_for_any_press(buttons);
        return;
    }
    screen.message("Refreshing", &format!("Connecting to {}...", config.wifi_ssid));
    if let Err(e) = net.connect(&config.wifi_ssid, &config.wifi_password) {
        log::warn!("Wi-Fi: {e:#}");
        screen.message("No Wi-Fi", &format!("{e:#}\n\nPress any button."));
        net.disconnect();
        wait_for_any_press(buttons);
        return;
    }
    // Dates and Sentry need the time; feeds still refresh without it.
    net.wait_for_time(Duration::from_secs(10));
    refresh::report_saved_crash(reporter);

    let outcome = refresh::refresh_all(&app.subs, config, reporter, |i, n, name| {
        screen.message("Refreshing", &format!("{} of {}\n\n{}", i + 1, n, name));
    });
    net.disconnect();
    app.reload();
    if !outcome.failed.is_empty() {
        let mut body = format!("{} updated, {} failed:\n", outcome.updated, outcome.failed.len());
        for (name, why) in outcome.failed.iter().take(12) {
            body.push_str(&format!("\n- {name}: {why}"));
        }
        body.push_str("\n\nPress any button.");
        screen.message("Refresh finished", &body);
        wait_for_any_press(buttons);
    }
}

fn wait_for_power_release(buttons: &Buttons) {
    let start = Instant::now();
    while buttons.power_held() && start.elapsed() < Duration::from_secs(10) {
        FreeRtos::delay_ms(POLL_MS);
    }
}

fn wait_for_any_press(buttons: &mut Buttons) {
    loop {
        FreeRtos::delay_ms(POLL_MS);
        if buttons.poll().is_some() {
            return;
        }
    }
}

/// Shows the sleep screen and turns the device off. The power button turns it
/// back on (a fresh start). On USB power, where the latch can't cut power,
/// the chip deep-sleeps and the power button wakes it.
fn sleep(screen: &mut Screen, buttons: &Buttons) -> ! {
    ui::message(&mut screen.frame, "Podcast Player", "Sleeping.\n\nPress the power button to wake up.");
    screen.fast_count = 0; // full refresh: the sleep screen stays up for a long time
    screen.show();
    let _ = screen.display.sleep();
    wait_for_power_release(buttons);
    unsafe {
        sys::gpio_hold_dis(POWER_LATCH_GPIO);
        sys::gpio_set_direction(POWER_LATCH_GPIO, sys::gpio_mode_t_GPIO_MODE_OUTPUT);
        sys::gpio_set_level(POWER_LATCH_GPIO, 0);
        sys::gpio_hold_en(POWER_LATCH_GPIO);
        sys::esp_deep_sleep_enable_gpio_wakeup(
            1 << POWER_BUTTON_GPIO,
            sys::esp_deepsleep_gpio_wake_up_mode_t_ESP_GPIO_WAKEUP_GPIO_LOW,
        );
        sys::esp_deep_sleep_start();
    }
}
