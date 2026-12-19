//! Hardware-independent logic for the Xteink X4 podcast firmware.
//!
//! Everything here builds and is tested on the host (`cargo test`); the
//! `x4` crate supplies the display, buttons, Wi-Fi and SD card.

pub mod buttons;
pub mod cache;
pub mod config;
pub mod date;
pub mod feed;
pub mod html;
pub mod opml;
pub mod sentry;
pub mod text;
