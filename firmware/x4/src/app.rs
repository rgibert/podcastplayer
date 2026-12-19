//! Screens and navigation.
//!
//! - Podcasts: "Refresh feeds" then every subscription.
//! - Episodes: a podcast's cached episodes, newest first.
//! - Notes: an episode's show notes, a page at a time.
//!
//! Side buttons move the selection (or turn pages in notes), Left/Right jump
//! a page, Confirm opens, Back goes back, Power sleeps.

use podcast_core::buttons::{Button, Press};
use podcast_core::cache::Index;
use podcast_core::date::format_date;
use podcast_core::opml::Subscription;
use podcast_core::text::{format_duration, page_count, to_latin1, wrap};

use crate::display::Frame;
use crate::storage;
use crate::ui::{self, Row, BODY_COLS, BODY_LINES, LIST_ROWS};

pub enum Screen {
    Podcasts { selected: usize },
    Episodes { podcast: usize, selected: usize },
    Notes { podcast: usize, entry: usize, page: usize },
}

/// What the main loop should do after a button press.
pub enum Action {
    None,
    Redraw,
    Refresh,
    Sleep,
}

pub struct App {
    pub subs: Vec<Subscription>,
    /// Cached index per subscription (None until fetched).
    pub indexes: Vec<Option<Index>>,
    pub screen: Screen,
    /// Wrapped lines of the open notes, so paging doesn't re-read the card.
    notes_lines: Vec<String>,
    notes_bold: usize,
    pub can_refresh: bool,
}

impl App {
    pub fn new(subs: Vec<Subscription>, can_refresh: bool) -> Self {
        let mut app =
            App { subs, indexes: vec![], screen: Screen::Podcasts { selected: 0 }, notes_lines: vec![], notes_bold: 0, can_refresh };
        app.reload();
        app
    }

    /// Re-reads the cache from the SD card (after a refresh).
    pub fn reload(&mut self) {
        self.indexes = self.subs.iter().map(|s| storage::load_index(&s.feed_url)).collect();
    }

    fn podcast_title(&self, i: usize) -> String {
        let from_cache = self.indexes[i].as_ref().map(|x| x.title.clone()).filter(|t| !t.is_empty());
        from_cache.unwrap_or_else(|| if self.subs[i].title.is_empty() { self.subs[i].feed_url.clone() } else { self.subs[i].title.clone() })
    }

    pub fn last_updated(&self) -> i64 {
        self.indexes.iter().flatten().map(|i| i.updated).max().unwrap_or(0)
    }

    pub fn handle(&mut self, press: Press) -> Action {
        if press.button == Button::Power {
            return Action::Sleep;
        }
        match &mut self.screen {
            Screen::Podcasts { selected } => {
                let count = self.subs.len() + 1; // + "Refresh feeds"
                match press.button {
                    Button::Confirm if *selected == 0 => return Action::Refresh,
                    Button::Confirm => {
                        let podcast = *selected - 1;
                        if self.indexes[podcast].is_none() {
                            return Action::None;
                        }
                        self.screen = Screen::Episodes { podcast, selected: 0 };
                    }
                    b => {
                        if !move_selection(selected, count, b) {
                            return Action::None;
                        }
                    }
                }
            }
            Screen::Episodes { podcast, selected } => {
                let podcast = *podcast;
                let count = self.indexes[podcast].as_ref().map_or(0, |i| i.entries.len());
                match press.button {
                    Button::Back => self.screen = Screen::Podcasts { selected: podcast + 1 },
                    Button::Confirm if count > 0 => {
                        let entry = *selected;
                        self.open_notes(podcast, entry);
                        self.screen = Screen::Notes { podcast, entry, page: 0 };
                    }
                    b => {
                        if !move_selection(selected, count, b) {
                            return Action::None;
                        }
                    }
                }
            }
            Screen::Notes { podcast, entry, page } => {
                let pages = page_count(self.notes_lines.len(), BODY_LINES);
                match press.button {
                    Button::Back | Button::Confirm => {
                        self.screen = Screen::Episodes { podcast: *podcast, selected: *entry };
                        self.notes_lines.clear();
                    }
                    Button::Down | Button::Right if *page + 1 < pages => *page += 1,
                    Button::Up | Button::Left if *page > 0 => *page -= 1,
                    _ => return Action::None,
                }
            }
        }
        Action::Redraw
    }

    fn open_notes(&mut self, podcast: usize, entry: usize) {
        let Some(index) = &self.indexes[podcast] else { return };
        let e = &index.entries[entry];
        let mut lines = wrap(&to_latin1(&e.title), ui::BODY_COLS);
        self.notes_bold = lines.len();
        let mut meta = format_date(e.published);
        if let Some(d) = e.duration_secs {
            if !meta.is_empty() {
                meta.push_str("  \u{b7}  ");
            }
            meta.push_str(&format_duration(d));
        }
        if !meta.is_empty() {
            lines.push(meta);
        }
        lines.push(String::new());
        let notes = storage::load_notes(&self.subs[podcast].feed_url, e.n).unwrap_or_default();
        if notes.trim().is_empty() {
            lines.push("No show notes.".into());
        } else {
            lines.extend(wrap(&to_latin1(&notes), BODY_COLS));
        }
        self.notes_lines = lines;
    }

    pub fn draw(&self, frame: &mut Frame) {
        frame.clear_white();
        match &self.screen {
            Screen::Podcasts { selected } => {
                ui::header(frame, "Podcasts");
                let mut rows = vec![Row {
                    title: "Refresh feeds".into(),
                    subtitle: if !self.can_refresh {
                        "Set wifi_ssid in podcasts/config.txt".into()
                    } else {
                        match self.last_updated() {
                            0 => "Download the latest episodes".into(),
                            t => format!("Last refreshed {}", format_date(t)),
                        }
                    },
                }];
                for (i, _) in self.subs.iter().enumerate() {
                    let subtitle = match &self.indexes[i] {
                        Some(x) => format!("{} episodes  \u{b7}  updated {}", x.entries.len(), format_date(x.updated)),
                        None => "Not downloaded yet".into(),
                    };
                    rows.push(Row { title: self.podcast_title(i), subtitle });
                }
                let (page, pages) = ui::list(frame, &rows, *selected);
                ui::footer(frame, ["", "Open", "Page up", "Page down"], &page_status(page, pages));
            }
            Screen::Episodes { podcast, selected } => {
                ui::header(frame, &self.podcast_title(*podcast));
                let rows: Vec<Row> = self.indexes[*podcast]
                    .iter()
                    .flat_map(|i| i.entries.iter())
                    .map(|e| {
                        let mut subtitle = format_date(e.published);
                        if let Some(d) = e.duration_secs {
                            subtitle.push_str(&format!("  \u{b7}  {}", format_duration(d)));
                        }
                        Row { title: e.title.clone(), subtitle }
                    })
                    .collect();
                let (page, pages) = ui::list(frame, &rows, *selected);
                ui::footer(frame, ["Back", "Notes", "Page up", "Page down"], &page_status(page, pages));
            }
            Screen::Notes { podcast, page, .. } => {
                ui::header(frame, &self.podcast_title(*podcast));
                ui::lines(frame, &self.notes_lines, *page, self.notes_bold);
                let pages = page_count(self.notes_lines.len(), BODY_LINES);
                ui::footer(frame, ["Back", "Back", "Previous", "Next"], &page_status(*page, pages));
            }
        }
    }
}

fn page_status(page: usize, pages: usize) -> String {
    if pages > 1 {
        format!("{}/{}", page + 1, pages)
    } else {
        String::new()
    }
}

/// Up/Down move one row, Left/Right one page. Returns whether anything changed.
fn move_selection(selected: &mut usize, count: usize, button: Button) -> bool {
    if count == 0 {
        return false;
    }
    let before = *selected;
    *selected = match button {
        Button::Up => before.checked_sub(1).unwrap_or(count - 1),
        Button::Down => (before + 1) % count,
        Button::Left => before.saturating_sub(LIST_ROWS),
        Button::Right => (before + LIST_ROWS).min(count - 1),
        _ => before,
    };
    *selected != before
}
