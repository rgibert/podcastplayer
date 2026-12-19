//! SSD1677 driver for the X4's 800x480 E Ink panel (GDEQ0426T82), and a
//! portrait framebuffer for embedded-graphics.
//!
//! The command sequences match the X4's stock firmware, as documented by the
//! open-source CrossPoint/FreeInk projects:
//!
//! - init: soft reset, internal temperature sensor, booster soft-start
//!   `AE C7 C3 C0 80`, gate count, border `80`, clear both RAMs to white;
//! - full refresh: border `C0`, update sequence `F7` (~1.8 s, flashes);
//! - fast refresh: border `C0`, update sequence `FC` (~0.5 s). It drives only
//!   the pixels that differ between the new image (B/W RAM) and the previous
//!   one (red RAM), so the previous frame is written back to red RAM afterwards.
//!
//! RAM is 1 bit per pixel, MSB first, 1 = white.

use embedded_graphics::pixelcolor::BinaryColor;
use embedded_graphics::prelude::*;
use esp_idf_svc::hal::delay::FreeRtos;
use esp_idf_svc::hal::gpio::{Input, Output, PinDriver};
use esp_idf_svc::hal::spi::{SpiDeviceDriver, SpiDriver};
use esp_idf_svc::sys::EspError;

pub const PANEL_WIDTH: u32 = 800;
pub const PANEL_HEIGHT: u32 = 480;
const ROW_BYTES: usize = (PANEL_WIDTH / 8) as usize;
pub const BUFFER_SIZE: usize = ROW_BYTES * PANEL_HEIGHT as usize;

/// The screen as the user holds it: portrait, buttons at the bottom.
pub const WIDTH: u32 = PANEL_HEIGHT;
pub const HEIGHT: u32 = PANEL_WIDTH;

mod cmd {
    pub const DRIVER_OUTPUT_CONTROL: u8 = 0x01;
    pub const BOOSTER_SOFT_START: u8 = 0x0C;
    pub const DEEP_SLEEP: u8 = 0x10;
    pub const DATA_ENTRY_MODE: u8 = 0x11;
    pub const SOFT_RESET: u8 = 0x12;
    pub const TEMP_SENSOR_CONTROL: u8 = 0x18;
    pub const MASTER_ACTIVATION: u8 = 0x20;
    pub const DISPLAY_UPDATE_CTRL1: u8 = 0x21;
    pub const DISPLAY_UPDATE_CTRL2: u8 = 0x22;
    pub const WRITE_RAM_BW: u8 = 0x24;
    pub const WRITE_RAM_RED: u8 = 0x26;
    pub const BORDER_WAVEFORM: u8 = 0x3C;
    pub const SET_RAM_X_RANGE: u8 = 0x44;
    pub const SET_RAM_Y_RANGE: u8 = 0x45;
    pub const AUTO_WRITE_BW_RAM: u8 = 0x46;
    pub const AUTO_WRITE_RED_RAM: u8 = 0x47;
    pub const SET_RAM_X_COUNTER: u8 = 0x4E;
    pub const SET_RAM_Y_COUNTER: u8 = 0x4F;
}

/// How to redraw the panel.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Refresh {
    /// Flashes black and white; clears ghosting.
    Full,
    /// Only changes the pixels that differ; quick but leaves some ghosting.
    Fast,
}

pub struct Ssd1677<'d> {
    spi: SpiDeviceDriver<'d, &'d SpiDriver<'d>>,
    dc: PinDriver<'d, Output>,
    rst: PinDriver<'d, Output>,
    busy: PinDriver<'d, Input>,
    /// Whether the panel's analog circuits are still on after a fast refresh.
    powered: bool,
    asleep: bool,
}

impl<'d> Ssd1677<'d> {
    pub fn new(
        spi: SpiDeviceDriver<'d, &'d SpiDriver<'d>>,
        dc: PinDriver<'d, Output>,
        rst: PinDriver<'d, Output>,
        busy: PinDriver<'d, Input>,
    ) -> Self {
        Self { spi, dc, rst, busy, powered: false, asleep: true }
    }

    fn command(&mut self, c: u8) -> Result<(), EspError> {
        self.dc.set_low()?;
        self.spi.write(&[c])
    }

    fn data(&mut self, d: &[u8]) -> Result<(), EspError> {
        self.dc.set_high()?;
        // Keep each transfer well under the DMA limit.
        for chunk in d.chunks(4000) {
            self.spi.write(chunk)?;
        }
        Ok(())
    }

    fn command_data(&mut self, c: u8, d: &[u8]) -> Result<(), EspError> {
        self.command(c)?;
        self.data(d)
    }

    /// BUSY is high while the controller works.
    fn wait_busy(&mut self, timeout_ms: u32) {
        let mut waited = 0;
        while self.busy.is_high() && waited < timeout_ms {
            FreeRtos::delay_ms(5);
            waited += 5;
        }
        if waited >= timeout_ms {
            log::warn!("display busy for over {timeout_ms} ms");
        }
    }

    /// Resets and configures the controller. Needed after power-up and deep sleep.
    pub fn init(&mut self) -> Result<(), EspError> {
        self.rst.set_high()?;
        FreeRtos::delay_ms(10);
        self.rst.set_low()?;
        FreeRtos::delay_ms(10);
        self.rst.set_high()?;
        FreeRtos::delay_ms(10);

        self.command(cmd::SOFT_RESET)?;
        FreeRtos::delay_ms(10);
        self.wait_busy(1000);

        self.command_data(cmd::TEMP_SENSOR_CONTROL, &[0x80])?; // internal sensor
        self.command_data(cmd::BOOSTER_SOFT_START, &[0xAE, 0xC7, 0xC3, 0xC0, 0x80])?;
        let gates = (PANEL_HEIGHT - 1) as u16;
        // Gate count, then scan mode 0x02 (interlaced, top to bottom).
        self.command_data(cmd::DRIVER_OUTPUT_CONTROL, &[(gates & 0xFF) as u8, (gates >> 8) as u8, 0x02])?;
        self.command_data(cmd::BORDER_WAVEFORM, &[0x80])?;
        self.set_full_window()?;
        // Fill both RAMs with white.
        self.command_data(cmd::AUTO_WRITE_BW_RAM, &[0xF7])?;
        self.wait_busy(1000);
        self.command_data(cmd::AUTO_WRITE_RED_RAM, &[0xF7])?;
        self.wait_busy(1000);
        self.powered = false;
        self.asleep = false;
        Ok(())
    }

    /// Points RAM writes at the whole panel: X increments, Y decrements
    /// (the gates are wired bottom to top).
    fn set_full_window(&mut self) -> Result<(), EspError> {
        let x_end = (PANEL_WIDTH - 1) as u16;
        let y_end = (PANEL_HEIGHT - 1) as u16;
        self.command_data(cmd::DATA_ENTRY_MODE, &[0x01])?;
        self.command_data(cmd::SET_RAM_X_RANGE, &[0, 0, (x_end & 0xFF) as u8, (x_end >> 8) as u8])?;
        self.command_data(cmd::SET_RAM_Y_RANGE, &[(y_end & 0xFF) as u8, (y_end >> 8) as u8, 0, 0])?;
        self.command_data(cmd::SET_RAM_X_COUNTER, &[0, 0])?;
        self.command_data(cmd::SET_RAM_Y_COUNTER, &[(y_end & 0xFF) as u8, (y_end >> 8) as u8])?;
        Ok(())
    }

    fn write_ram(&mut self, ram: u8, buffer: &[u8]) -> Result<(), EspError> {
        self.set_full_window()?;
        self.command_data(ram, buffer)
    }

    /// Shows `buffer` (panel layout, [`BUFFER_SIZE`] bytes).
    pub fn show(&mut self, buffer: &[u8], refresh: Refresh) -> Result<(), EspError> {
        if self.asleep {
            self.init()?;
        }
        self.write_ram(cmd::WRITE_RAM_BW, buffer)?;
        match refresh {
            Refresh::Full => {
                self.write_ram(cmd::WRITE_RAM_RED, buffer)?;
                self.command_data(cmd::DISPLAY_UPDATE_CTRL1, &[0x40])?; // ignore red RAM
                self.command_data(cmd::BORDER_WAVEFORM, &[0xC0])?;
                self.command_data(cmd::DISPLAY_UPDATE_CTRL2, &[0xF7])?;
                self.command(cmd::MASTER_ACTIVATION)?;
                self.wait_busy(5000);
                self.powered = false; // 0xF7 powers the analog circuits down
            }
            Refresh::Fast => {
                self.command_data(cmd::DISPLAY_UPDATE_CTRL1, &[0x00])?; // compare with red RAM
                self.command_data(cmd::BORDER_WAVEFORM, &[0xC0])?;
                self.command_data(cmd::DISPLAY_UPDATE_CTRL2, &[0xFC])?;
                self.command(cmd::MASTER_ACTIVATION)?;
                self.wait_busy(3000);
                self.powered = true; // 0xFC leaves them on
                // The next fast refresh compares against this frame.
                self.write_ram(cmd::WRITE_RAM_RED, buffer)?;
            }
        }
        Ok(())
    }

    /// Turns the panel's analog circuits off; the image stays.
    pub fn power_off(&mut self) -> Result<(), EspError> {
        if self.powered {
            self.command_data(cmd::BORDER_WAVEFORM, &[0x80])?;
            self.command_data(cmd::DISPLAY_UPDATE_CTRL2, &[0x03])?;
            self.command(cmd::MASTER_ACTIVATION)?;
            self.wait_busy(1000);
            self.powered = false;
        }
        Ok(())
    }

    /// Deep sleep: lowest power, image stays. [`init`](Self::init) wakes it.
    pub fn sleep(&mut self) -> Result<(), EspError> {
        self.power_off()?;
        self.command_data(cmd::DEEP_SLEEP, &[0x01])?;
        self.asleep = true;
        Ok(())
    }
}

/// A portrait framebuffer ([`WIDTH`] x [`HEIGHT`]) stored in panel layout.
pub struct Frame {
    pub buffer: Vec<u8>,
}

impl Frame {
    pub fn new() -> Self {
        Self { buffer: vec![0xFF; BUFFER_SIZE] }
    }

    pub fn clear_white(&mut self) {
        self.buffer.fill(0xFF);
    }

    /// Portrait (x, y) to panel (x, y): rotated 90 degrees clockwise.
    #[inline]
    fn set(&mut self, x: u32, y: u32, black: bool) {
        let px = y;
        let py = PANEL_HEIGHT - 1 - x;
        let i = py as usize * ROW_BYTES + (px / 8) as usize;
        let bit = 0x80 >> (px % 8);
        if black {
            self.buffer[i] &= !bit;
        } else {
            self.buffer[i] |= bit;
        }
    }
}

impl Default for Frame {
    fn default() -> Self {
        Self::new()
    }
}

impl OriginDimensions for Frame {
    fn size(&self) -> Size {
        Size::new(WIDTH, HEIGHT)
    }
}

impl DrawTarget for Frame {
    type Color = BinaryColor;
    type Error = core::convert::Infallible;

    fn draw_iter<I>(&mut self, pixels: I) -> Result<(), Self::Error>
    where
        I: IntoIterator<Item = Pixel<Self::Color>>,
    {
        for Pixel(p, color) in pixels {
            if p.x >= 0 && p.y >= 0 && (p.x as u32) < WIDTH && (p.y as u32) < HEIGHT {
                self.set(p.x as u32, p.y as u32, color.is_on());
            }
        }
        Ok(())
    }
}
