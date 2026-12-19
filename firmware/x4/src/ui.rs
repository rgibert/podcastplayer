//! Drawing the screens. Portrait 480x800: a black title bar, the body, and a
//! footer that labels the four front buttons (Back, Confirm, Left, Right).

use embedded_graphics::mono_font::iso_8859_1::{FONT_10X20, FONT_6X13, FONT_9X18_BOLD};
use embedded_graphics::mono_font::{MonoFont, MonoTextStyle};
use embedded_graphics::pixelcolor::BinaryColor;
use embedded_graphics::prelude::*;
use embedded_graphics::primitives::{Line, PrimitiveStyle, Rectangle};
use embedded_graphics::text::{Alignment, Baseline, Text, TextStyleBuilder};
use podcast_core::text::{ellipsize, to_latin1, wrap};

use crate::display::{Frame, HEIGHT, WIDTH};

pub const MARGIN: i32 = 12;
const HEADER_H: i32 = 44;
const FOOTER_H: i32 = 34;
pub const BODY_TOP: i32 = HEADER_H + 6;
pub const BODY_BOTTOM: i32 = HEIGHT as i32 - FOOTER_H - 4;

pub const BODY_FONT: &MonoFont = &FONT_10X20;
const SMALL_FONT: &MonoFont = &FONT_6X13;
const BOLD_FONT: &MonoFont = &FONT_9X18_BOLD;
pub const LINE_H: i32 = 22;
const ROW_H: i32 = 52;

/// Characters per line of body text.
pub const BODY_COLS: usize = ((WIDTH as i32 - 2 * MARGIN) / 10) as usize;
/// Lines of body text per page.
pub const BODY_LINES: usize = ((BODY_BOTTOM - BODY_TOP) / LINE_H) as usize;
/// List rows per page.
pub const LIST_ROWS: usize = ((BODY_BOTTOM - BODY_TOP) / ROW_H) as usize;

fn style(font: &'static MonoFont<'static>, on: bool) -> MonoTextStyle<'static, BinaryColor> {
    MonoTextStyle::new(font, if on { BinaryColor::On } else { BinaryColor::Off })
}

fn text(frame: &mut Frame, s: &str, x: i32, y: i32, font: &'static MonoFont<'static>, black: bool) {
    let _ = Text::with_baseline(&to_latin1(s), Point::new(x, y), style(font, black), Baseline::Top).draw(frame);
}

fn cols(font: &MonoFont, width: i32) -> usize {
    (width / (font.character_size.width + font.character_spacing) as i32).max(1) as usize
}

/// Title bar, white on black.
pub fn header(frame: &mut Frame, title: &str) {
    let _ = Rectangle::new(Point::zero(), Size::new(WIDTH, HEADER_H as u32))
        .into_styled(PrimitiveStyle::with_fill(BinaryColor::On))
        .draw(frame);
    let title = ellipsize(&to_latin1(title), cols(BOLD_FONT, WIDTH as i32 - 2 * MARGIN));
    text(frame, &title, MARGIN, (HEADER_H - 18) / 2, BOLD_FONT, false);
}

/// Labels for the four front buttons, left to right, and an optional status in the middle.
pub fn footer(frame: &mut Frame, labels: [&str; 4], status: &str) {
    let top = HEIGHT as i32 - FOOTER_H;
    let _ = Line::new(Point::new(0, top), Point::new(WIDTH as i32, top))
        .into_styled(PrimitiveStyle::with_stroke(BinaryColor::On, 1))
        .draw(frame);
    let slot = WIDTH as i32 / 4;
    let centered = TextStyleBuilder::new().alignment(Alignment::Center).baseline(Baseline::Top).build();
    for (i, label) in labels.iter().enumerate() {
        let x = slot * i as i32 + slot / 2;
        let _ = Text::with_text_style(label, Point::new(x, top + 4), style(SMALL_FONT, true), centered).draw(frame);
    }
    if !status.is_empty() {
        let _ = Text::with_text_style(&to_latin1(status), Point::new(WIDTH as i32 / 2, top + 19), style(SMALL_FONT, true), centered)
            .draw(frame);
    }
}

/// One list row.
pub struct Row {
    pub title: String,
    pub subtitle: String,
}

/// A page of rows with the selected one inverted. Returns the page shown.
pub fn list(frame: &mut Frame, rows: &[Row], selected: usize) -> (usize, usize) {
    let pages = rows.len().div_ceil(LIST_ROWS).max(1);
    let page = selected / LIST_ROWS;
    let title_cols = cols(BODY_FONT, WIDTH as i32 - 2 * MARGIN);
    let sub_cols = cols(SMALL_FONT, WIDTH as i32 - 2 * MARGIN);
    for (i, row) in rows.iter().enumerate().skip(page * LIST_ROWS).take(LIST_ROWS) {
        let y = BODY_TOP + ((i - page * LIST_ROWS) as i32) * ROW_H;
        let is_sel = i == selected;
        if is_sel {
            let _ = Rectangle::new(Point::new(0, y), Size::new(WIDTH, ROW_H as u32 - 2))
                .into_styled(PrimitiveStyle::with_fill(BinaryColor::On))
                .draw(frame);
        } else {
            let _ = Line::new(Point::new(MARGIN, y + ROW_H - 2), Point::new(WIDTH as i32 - MARGIN, y + ROW_H - 2))
                .into_styled(PrimitiveStyle::with_stroke(BinaryColor::On, 1))
                .draw(frame);
        }
        text(frame, &ellipsize(&to_latin1(&row.title), title_cols), MARGIN, y + 6, BODY_FONT, !is_sel);
        text(frame, &ellipsize(&to_latin1(&row.subtitle), sub_cols), MARGIN, y + 30, SMALL_FONT, !is_sel);
    }
    (page, pages)
}

/// Pre-wrapped text lines, one page of them.
pub fn lines(frame: &mut Frame, lines: &[String], page: usize, first_bold: usize) {
    for (i, line) in lines.iter().skip(page * BODY_LINES).take(BODY_LINES).enumerate() {
        let abs = page * BODY_LINES + i;
        let font = if abs < first_bold { BOLD_FONT } else { BODY_FONT };
        text(frame, line, MARGIN, BODY_TOP + i as i32 * LINE_H, font, true);
    }
}

/// A full-screen message: a title and wrapped text.
pub fn message(frame: &mut Frame, title: &str, body: &str) {
    frame.clear_white();
    header(frame, title);
    let wrapped = wrap(&to_latin1(body), BODY_COLS);
    lines(frame, &wrapped, 0, 0);
}
