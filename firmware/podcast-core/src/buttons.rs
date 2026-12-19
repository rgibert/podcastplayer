//! Xteink X4 buttons.
//!
//! The four front buttons share a resistor ladder on GPIO1 and the two side
//! buttons share one on GPIO2, so each press shows up as a voltage band on a
//! 12-bit ADC reading (11 dB attenuation). The bands are the midpoints between
//! readings recorded on real devices:
//!
//! | pin   | none  | Back | Confirm | Left | Right | Up   | Down |
//! |-------|-------|------|---------|------|-------|------|------|
//! | GPIO1 | >3900 | 3512 | 2694    | 1493 | 5     |      |      |
//! | GPIO2 | >3900 |      |         |      |       | 2242 | 5    |
//!
//! The power button is a plain active-low input on GPIO3.

/// A button on the X4.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Button {
    Back,
    Confirm,
    Left,
    Right,
    Up,
    Down,
    Power,
}

/// Readings above this mean no button on that ladder is pressed.
pub const ADC_NO_BUTTON: u16 = 3900;

/// The button pressed on the front ladder (GPIO1), if any.
pub fn front_button(raw: u16) -> Option<Button> {
    match raw {
        r if r > ADC_NO_BUTTON => None,
        r if r > 3100 => Some(Button::Back),
        r if r > 2090 => Some(Button::Confirm),
        r if r > 750 => Some(Button::Left),
        _ => Some(Button::Right),
    }
}

/// The button pressed on the side ladder (GPIO2), if any.
pub fn side_button(raw: u16) -> Option<Button> {
    match raw {
        r if r > ADC_NO_BUTTON => None,
        r if r > 1120 => Some(Button::Up),
        _ => Some(Button::Down),
    }
}

/// How long a press must last to count as a long press.
pub const LONG_PRESS_MS: u32 = 800;

/// A finished press.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Press {
    pub button: Button,
    pub long: bool,
}

/// Turns sampled button states into presses.
///
/// A button has to read the same on two samples in a row before it counts
/// (debounce). A press is reported when the button is released, or as a long
/// press as soon as it has been held for [`LONG_PRESS_MS`], so holding a
/// button doesn't wait for the release.
#[derive(Default)]
pub struct Debouncer {
    candidate: Option<Button>,
    stable: Option<Button>,
    held_ms: u32,
    long_sent: bool,
}

impl Debouncer {
    pub fn new() -> Self {
        Self::default()
    }

    /// Feeds one sample taken `elapsed_ms` after the previous one.
    pub fn sample(&mut self, now: Option<Button>, elapsed_ms: u32) -> Option<Press> {
        if now != self.candidate {
            self.candidate = now;
            return None;
        }
        if now == self.stable {
            if let Some(button) = self.stable {
                self.held_ms = self.held_ms.saturating_add(elapsed_ms);
                if !self.long_sent && self.held_ms >= LONG_PRESS_MS {
                    self.long_sent = true;
                    return Some(Press { button, long: true });
                }
            }
            return None;
        }
        // The stable state changes: a release (or a switch to another button)
        // finishes the previous press.
        let finished = match self.stable {
            Some(button) if !self.long_sent => Some(Press { button, long: false }),
            _ => None,
        };
        self.stable = now;
        self.held_ms = 0;
        self.long_sent = false;
        finished
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decodes_recorded_readings() {
        for (raw, b) in [(3597, Button::Back), (2666, Button::Confirm), (1470, Button::Left), (6, Button::Right)] {
            assert_eq!(front_button(raw), Some(b));
        }
        assert_eq!(front_button(4095), None);
        assert_eq!(side_button(2205), Some(Button::Up));
        assert_eq!(side_button(3), Some(Button::Down));
        assert_eq!(side_button(4000), None);
    }

    #[test]
    fn short_press_reported_on_release() {
        let mut d = Debouncer::new();
        let samples = [None, Some(Button::Up), Some(Button::Up), Some(Button::Up), None, None];
        let presses: Vec<_> = samples.iter().filter_map(|s| d.sample(*s, 20)).collect();
        assert_eq!(presses, vec![Press { button: Button::Up, long: false }]);
    }

    #[test]
    fn glitch_is_ignored() {
        let mut d = Debouncer::new();
        let samples = [None, Some(Button::Left), None, None];
        assert!(samples.iter().filter_map(|s| d.sample(*s, 20)).next().is_none());
    }

    #[test]
    fn long_press_reported_once_while_held() {
        let mut d = Debouncer::new();
        let mut presses = vec![];
        presses.extend(d.sample(Some(Button::Power), 20));
        for _ in 0..100 {
            presses.extend(d.sample(Some(Button::Power), 20));
        }
        presses.extend(d.sample(None, 20));
        presses.extend(d.sample(None, 20));
        assert_eq!(presses, vec![Press { button: Button::Power, long: true }]);
    }
}
