//! Button sampling: two ADC resistor ladders plus the power button.

use anyhow::Result;
use esp_idf_svc::hal::adc::attenuation::DB_12;
use esp_idf_svc::hal::adc::oneshot::config::AdcChannelConfig;
use esp_idf_svc::hal::adc::oneshot::{AdcChannelDriver, AdcDriver};
use esp_idf_svc::hal::adc::ADC1;
use esp_idf_svc::hal::gpio::{Gpio1, Gpio2, Gpio3, Input, PinDriver, Pull};
use podcast_core::buttons::{self, Button, Debouncer, Press};

/// How often buttons are sampled.
pub const POLL_MS: u32 = 20;

pub struct Buttons {
    read_ladders: Box<dyn FnMut() -> (u16, u16)>,
    power: PinDriver<'static, Input>,
    debouncer: Debouncer,
}

impl Buttons {
    pub fn new(adc1: ADC1<'static>, front: Gpio1<'static>, side: Gpio2<'static>, power: Gpio3<'static>) -> Result<Self> {
        let adc: &'static AdcDriver<'static, _> = Box::leak(Box::new(AdcDriver::new(adc1)?));
        let config = AdcChannelConfig { attenuation: DB_12, ..Default::default() };
        let mut front = AdcChannelDriver::new(adc, front, &config)?;
        let mut side = AdcChannelDriver::new(adc, side, &config)?;
        let read_ladders = Box::new(move || {
            let f = front.read_raw().unwrap_or(4095);
            let s = side.read_raw().unwrap_or(4095);
            (f, s)
        });
        Ok(Self { read_ladders, power: PinDriver::input(power, Pull::Up)?, debouncer: Debouncer::new() })
    }

    /// The button held right now, if any.
    pub fn current(&mut self) -> Option<Button> {
        if self.power.is_low() {
            return Some(Button::Power);
        }
        let (f, s) = (self.read_ladders)();
        buttons::front_button(f).or_else(|| buttons::side_button(s))
    }

    /// Takes one sample; returns a press when one finishes.
    pub fn poll(&mut self) -> Option<Press> {
        let now = self.current();
        self.debouncer.sample(now, POLL_MS)
    }

    pub fn power_held(&self) -> bool {
        self.power.is_low()
    }
}
