# Xteink X4 firmware

Firmware for the [Xteink X4](https://www.xteink.com/) (ESP32-C3, 4.3" 800x480 E Ink), written in Rust on ESP-IDF.

The X4 has **no speaker or audio output**, so this firmware doesn't play podcasts. It's a companion to the Android app:

- It keeps your podcasts' recent episodes and their show notes on the SD card.
- It refreshes them over Wi-Fi, so you can see what's new and read show notes on E Ink, away from your phone.

For the Xteink **S4** (Android 11), use the Android app's E Ink build instead.

## What it does

- **Podcasts:** "Refresh feeds", then every subscription, with episode counts and when each was last updated.
- **Episodes:** a podcast's latest episodes (30 by default), newest first, with date and length.
- **Show notes:** an episode's notes as plain text, a page at a time.
- **Offline:** everything is cached on the SD card, so browsing doesn't need Wi-Fi. Only a refresh connects.
- **Power:** the power button, or 10 minutes without a press, turns the device off with a sleep screen. The power button turns it back on.
- **Sentry:** error and performance reports, on by default. See [Sentry](#sentry).

| Button | Lists | Show notes |
|---|---|---|
| Up / Down (side) | Move the selection | Previous / next page |
| Left / Right (front) | Page up / down | Previous / next page |
| Confirm | Open | Back to the list |
| Back | Back | Back to the list |
| Power | Sleep | Sleep |

## SD card setup

The card must be FAT32. Make a `podcasts` folder at its root containing:

- `subscriptions.opml`, exported from the Android app (**Profile → Export OPML**). Instead, you can provide `feeds.txt` with one feed URL per line; anything after the URL on a line is used as the title.
- `config.txt`:

  ```text
  wifi_ssid = Your network
  wifi_password = its password
  # max_episodes = 30        per podcast, 1-200
  # sentry = off             turns off error and performance reports
  # sentry_dsn = https://…   overrides the DSN built into the firmware
  # sentry_traces_sample_rate = 1.0
  ```

The firmware creates `podcasts/cache/` for downloaded episode lists and show notes. Deleting that folder is safe.

Only RSS feeds are supported, which covers almost all podcasts. Wi-Fi must be 2.4 GHz WPA2 (or open).

## Flashing

Flashing replaces the X4's firmware. **Back up the stock firmware first** so you can go back:

```sh
cargo install espflash
espflash read-flash 0 0x1000000 x4-stock-backup.bin
```

Then flash a release image over USB-C. Each `v*` release has `podcastplayer-<version>-x4-full.bin`, which contains the bootloader, partition table and app:

```sh
espflash write-bin 0x0 podcastplayer-<version>-x4-full.bin
```

To go back to the stock firmware: `espflash write-bin 0x0 x4-stock-backup.bin`.

## Building

```sh
cargo install ldproxy espflash
cd firmware/x4
cargo build --release                # first build downloads ESP-IDF (~1 GB) into .embuild/
cargo run --release                  # build, flash and open the serial monitor
```

`rust-toolchain.toml` pins a nightly. ESP-IDF's `riscv32imc-esp-espidf` target needs `build-std`. Recent nightlies' `std` doesn't build for ESP-IDF, because its bundled `libc` changed the `stat` layout, so update the pin with care.

| Purpose | Env var at build time |
|---|---|
| Sentry DSN built into the firmware | `SENTRY_DSN` |
| Version shown in Sentry releases | `APP_VERSION` (defaults to the crate version) |

### Layout

- `podcast-core/`: hardware-independent logic, with host tests: `cd podcast-core && cargo test`.
  - `feed`: streaming RSS parser that stops after N items, so multi-megabyte feeds fit in the C3's RAM;
  - `opml`: OPML and plain feed lists;
  - `html`: show notes to plain text;
  - `text`: Latin-1 folding, wrapping and paging;
  - `date`: RFC 822 dates and iTunes durations;
  - `buttons`: resistor-ladder decoding and debouncing;
  - `cache`: on-card cache format;
  - `config`: `config.txt`;
  - `sentry`: envelope building.
- `x4/`: the firmware.
  - `display`: SSD1677 driver and portrait framebuffer;
  - `input`: ADC buttons;
  - `storage`: SD card on the shared SPI bus;
  - `net`: Wi-Fi, SNTP and HTTPS with the certificate bundle;
  - `refresh`: feeds into the cache;
  - `reporting`: Sentry;
  - `ui` and `app`: screens.

### Hardware notes

Pins and panel sequences come from the open-source [CrossPoint Reader](https://github.com/crosspoint-reader/crosspoint-reader) and [FreeInk SDK](https://github.com/Free-Ink/freeink-sdk) projects (MIT):

- **Display (SSD1677):** SCLK 8, MOSI 10, CS 21, DC 4, RST 5, BUSY 6. SPI at 16 MHz.
- **SD card:** MISO 7, CS 12, sharing the display's SPI bus.
- **Buttons:**
  - GPIO1 is a resistor ladder for Back, Confirm, Left and Right;
  - GPIO2 is a resistor ladder for Up and Down;
  - GPIO3 is the power button, active low.
- **Power:** GPIO13 is the battery latch. High keeps the device on, low turns it off.

This targets the original X4 only. The X4 Pro (ESP32-S3, touch screen) and the X3 (UC8253 panel) have different hardware and aren't supported.

## Sentry

Error and performance monitoring are on by default, matching the Android app. They work when the firmware has a DSN: CI builds use the `SENTRY_DSN_X4` repository secret, or `SENTRY_DSN` if that isn't set.

- **Errors:** feed parsing and SD card errors, and crashes. A crash is saved to the card and sent on the next refresh. Network and server errors aren't reported.
- **Performance:** one `feeds.refresh` transaction per refresh, with a span per feed.

Feed URLs are reported without query strings or credentials. Reports only go out during a refresh, while Wi-Fi is on.

Put `sentry = off` in `config.txt` to turn both off.
