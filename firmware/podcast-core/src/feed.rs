//! Streaming RSS parser.
//!
//! The ESP32-C3 has about 300 KB of free RAM and some podcast feeds are
//! several megabytes, so the feed is read as a stream: each `<item>` is
//! handed to a callback as soon as it ends and then dropped, and parsing
//! stops after `max_items` items. Feeds list their newest episodes first.

use std::io::BufRead;

use quick_xml::events::{BytesStart, Event};
use quick_xml::Reader;

use crate::{date, html};

/// Limits for one feed.
#[derive(Clone, Copy, Debug)]
pub struct Limits {
    /// Items to read before stopping.
    pub max_items: usize,
    /// Show notes are cut to this many bytes of plain text.
    pub max_notes_bytes: usize,
}

impl Default for Limits {
    fn default() -> Self {
        Self { max_items: 30, max_notes_bytes: 8 * 1024 }
    }
}

/// The podcast itself.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Channel {
    pub title: String,
    pub author: String,
}

/// One episode.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Item {
    pub guid: String,
    pub title: String,
    /// Unix seconds, or 0 when the feed has no usable date.
    pub published: i64,
    pub duration_secs: Option<u32>,
    /// Plain-text show notes.
    pub notes: String,
    pub enclosure_url: String,
}

#[derive(Debug)]
pub enum FeedError {
    /// The document isn't RSS (no `<rss>`/`<channel>`), e.g. an HTML error page.
    NotAFeed,
    /// Reading the source failed (e.g. the connection dropped).
    Io(String),
    Xml(String),
    /// The callback asked to stop with an error (e.g. the SD card failed).
    Callback(String),
}

impl std::fmt::Display for FeedError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            FeedError::NotAFeed => write!(f, "not an RSS feed"),
            FeedError::Io(e) => write!(f, "read error: {e}"),
            FeedError::Xml(e) => write!(f, "XML error: {e}"),
            FeedError::Callback(e) => write!(f, "{e}"),
        }
    }
}

impl std::error::Error for FeedError {}

#[derive(Clone, Copy, PartialEq)]
enum Field {
    None,
    ChannelTitle,
    ChannelAuthor,
    Title,
    Guid,
    PubDate,
    Duration,
    Description,
    ContentEncoded,
    Summary,
}

/// Raw HTML is kept up to this multiple of the notes limit before conversion,
/// since markup shrinks a lot when converted to text.
const RAW_NOTES_FACTOR: usize = 3;

/// Parses a feed, calling `on_item` for each episode in document order.
/// Returns the channel once the feed ends or `max_items` items have been read.
pub fn parse<R: BufRead>(
    source: R,
    limits: Limits,
    mut on_item: impl FnMut(Item) -> Result<(), String>,
) -> Result<Channel, FeedError> {
    let mut reader = Reader::from_reader(source);
    {
        let config = reader.config_mut();
        config.trim_text(false);
        config.check_end_names = false;
        config.expand_empty_elements = false;
    }
    let raw_cap = limits.max_notes_bytes * RAW_NOTES_FACTOR;

    let mut buf = Vec::with_capacity(1024);
    let mut channel = Channel::default();
    let mut seen_channel = false;
    let mut depth_in_channel: Option<usize> = None; // depth of <channel>
    let mut depth = 0usize;
    let mut item: Option<Item> = None;
    let mut field = Field::None;
    let mut text = String::new();
    // Show notes candidates, best first: content:encoded, description, itunes:summary.
    let mut notes: [String; 3] = Default::default();
    let mut items = 0usize;

    loop {
        let event = reader.read_event_into(&mut buf).map_err(|e| match e {
            quick_xml::Error::Io(io) => FeedError::Io(io.to_string()),
            other => FeedError::Xml(other.to_string()),
        })?;
        match event {
            Event::Start(e) => {
                depth += 1;
                let name = e.name();
                let name = name.as_ref();
                if name == b"channel" {
                    seen_channel = true;
                    depth_in_channel = Some(depth);
                } else if name == b"item" {
                    item = Some(Item::default());
                    notes.iter_mut().for_each(String::clear);
                } else {
                    field = field_for(name, item.is_some(), depth_in_channel.map(|d| depth == d + 1));
                    text.clear();
                }
            }
            Event::Empty(e) => {
                if let Some(it) = item.as_mut() {
                    if e.name().as_ref() == b"enclosure" {
                        it.enclosure_url = attr(&reader, &e, b"url").unwrap_or_default();
                    }
                }
            }
            Event::Text(e) => {
                if field != Field::None {
                    let s = e.unescape().map(|s| s.into_owned()).unwrap_or_else(|_| {
                        // HTML entities such as &nbsp; aren't valid XML: decode them leniently.
                        html::decode_entities(&reader.decoder().decode(&e).unwrap_or_default())
                    });
                    append(&mut text, &s, cap_for(field, raw_cap));
                }
            }
            Event::CData(e) => {
                if field != Field::None {
                    let s = String::from_utf8_lossy(&e);
                    append(&mut text, &s, cap_for(field, raw_cap));
                }
            }
            Event::End(e) => {
                let name = e.name();
                let name = name.as_ref();
                if name == b"item" {
                    if let Some(mut it) = item.take() {
                        let raw = notes.iter().find(|n| !n.trim().is_empty()).map_or("", |s| s.as_str());
                        it.notes = truncate(html::to_text(raw), limits.max_notes_bytes);
                        if it.guid.is_empty() {
                            it.guid = if it.enclosure_url.is_empty() { it.title.clone() } else { it.enclosure_url.clone() };
                        }
                        on_item(it).map_err(FeedError::Callback)?;
                        items += 1;
                        if items >= limits.max_items {
                            break;
                        }
                    }
                } else if name == b"channel" {
                    depth_in_channel = None;
                } else if field != Field::None {
                    store(field, std::mem::take(&mut text), &mut channel, item.as_mut(), &mut notes);
                    field = Field::None;
                }
                depth = depth.saturating_sub(1);
            }
            Event::Eof => break,
            _ => {}
        }
        buf.clear();
    }
    if !seen_channel {
        return Err(FeedError::NotAFeed);
    }
    Ok(channel)
}

fn field_for(name: &[u8], in_item: bool, direct_channel_child: Option<bool>) -> Field {
    if in_item {
        return match name {
            b"title" => Field::Title,
            b"guid" => Field::Guid,
            b"pubDate" => Field::PubDate,
            b"itunes:duration" => Field::Duration,
            b"description" => Field::Description,
            b"content:encoded" => Field::ContentEncoded,
            b"itunes:summary" => Field::Summary,
            _ => Field::None,
        };
    }
    // Only <channel>'s own title, not <image><title>.
    match (name, direct_channel_child) {
        (b"title", Some(true)) => Field::ChannelTitle,
        (b"itunes:author", Some(true)) => Field::ChannelAuthor,
        _ => Field::None,
    }
}

fn cap_for(field: Field, raw_cap: usize) -> usize {
    match field {
        Field::Description | Field::ContentEncoded | Field::Summary => raw_cap,
        _ => 2048,
    }
}

fn store(field: Field, value: String, channel: &mut Channel, item: Option<&mut Item>, notes: &mut [String; 3]) {
    match (field, item) {
        (Field::ChannelTitle, _) => channel.title = collapse(&value),
        (Field::ChannelAuthor, _) => channel.author = collapse(&value),
        (Field::Title, Some(it)) => it.title = collapse(&html::to_text(&value)),
        (Field::Guid, Some(it)) => it.guid = value.trim().to_string(),
        (Field::PubDate, Some(it)) => it.published = date::parse_rfc822(&value).unwrap_or(0),
        (Field::Duration, Some(it)) => it.duration_secs = date::parse_duration(&value),
        // Keep only the best source seen so far, so at most one copy of the
        // notes is held at a time (they can be tens of kilobytes).
        (Field::ContentEncoded, Some(_)) => {
            notes[0] = value;
            notes[1] = String::new();
            notes[2] = String::new();
        }
        (Field::Description, Some(_)) if notes[0].trim().is_empty() && !value.trim().is_empty() => {
            notes[1] = value;
            notes[2] = String::new();
        }
        (Field::Summary, Some(_)) if notes[0].trim().is_empty() && notes[1].trim().is_empty() => notes[2] = value,
        _ => {}
    }
}

fn attr<R>(reader: &Reader<R>, e: &BytesStart<'_>, key: &[u8]) -> Option<String> {
    e.attributes()
        .flatten()
        .find(|a| a.key.as_ref() == key)
        .and_then(|a| a.decode_and_unescape_value(reader.decoder()).ok())
        .map(|v| v.trim().to_string())
}

fn append(text: &mut String, s: &str, cap: usize) {
    if text.len() >= cap {
        return;
    }
    let room = cap - text.len();
    if s.len() <= room {
        text.push_str(s);
    } else {
        text.push_str(&s[..floor_char_boundary(s, room)]);
    }
}

fn truncate(mut s: String, max: usize) -> String {
    if s.len() > max {
        s.truncate(floor_char_boundary(&s, max));
        s.push_str("...");
    }
    s
}

fn floor_char_boundary(s: &str, mut i: usize) -> usize {
    while i > 0 && !s.is_char_boundary(i) {
        i -= 1;
    }
    i
}

fn collapse(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    const FEED: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:content="http://purl.org/rss/1.0/modules/content/">
<channel>
  <title>Example  Show</title>
  <itunes:author>Jane</itunes:author>
  <image><title>Image title</title><url>https://example.com/i.png</url></image>
  <item>
    <title>Ep 2: Fish &amp; Chips</title>
    <guid isPermaLink="false">ep-2</guid>
    <pubDate>Tue, 03 Jun 2025 09:00:00 GMT</pubDate>
    <itunes:duration>1:02:03</itunes:duration>
    <description>Short &lt;b&gt;desc&lt;/b&gt;&nbsp;here</description>
    <content:encoded><![CDATA[<p>Long notes</p><ul><li>One</li></ul>]]></content:encoded>
    <enclosure url="https://example.com/2.mp3" length="1" type="audio/mpeg"/>
  </item>
  <item>
    <title>Ep 1</title>
    <description>Only &lt;i&gt;description&lt;/i&gt;</description>
    <enclosure url="https://example.com/1.mp3" type="audio/mpeg"/>
  </item>
  <item><title>Ep 0</title></item>
</channel>
</rss>"#;

    fn collect(xml: &str, limits: Limits) -> (Result<Channel, FeedError>, Vec<Item>) {
        let mut items = vec![];
        let ch = parse(xml.as_bytes(), limits, |it| {
            items.push(it);
            Ok(())
        });
        (ch, items)
    }

    #[test]
    fn parses_channel_and_items() {
        let (ch, items) = collect(FEED, Limits::default());
        let ch = ch.unwrap();
        assert_eq!(ch.title, "Example Show");
        assert_eq!(ch.author, "Jane");
        assert_eq!(items.len(), 3);
        let e2 = &items[0];
        assert_eq!(e2.title, "Ep 2: Fish & Chips");
        assert_eq!(e2.guid, "ep-2");
        assert_eq!(e2.published, 1_748_941_200);
        assert_eq!(e2.duration_secs, Some(3723));
        assert_eq!(e2.notes, "Long notes\n\n- One");
        assert_eq!(e2.enclosure_url, "https://example.com/2.mp3");
        // Falls back to the description, and to the enclosure for the guid.
        assert_eq!(items[1].notes, "Only description");
        assert_eq!(items[1].guid, "https://example.com/1.mp3");
    }

    #[test]
    fn stops_after_max_items() {
        let (ch, items) = collect(FEED, Limits { max_items: 1, ..Limits::default() });
        assert!(ch.is_ok());
        assert_eq!(items.len(), 1);
    }

    #[test]
    fn truncates_notes() {
        let (_, items) = collect(FEED, Limits { max_items: 1, max_notes_bytes: 4 });
        assert_eq!(items[0].notes, "Long...");
    }

    #[test]
    fn rejects_html_pages() {
        let (ch, _) = collect("<html><body><p>Not found</p></body></html>", Limits::default());
        assert!(matches!(ch, Err(FeedError::NotAFeed)));
    }

    #[test]
    fn description_with_html_entities() {
        let (_, items) = collect(
            r#"<rss><channel><title>T</title><item><title>A</title><description>x&nbsp;y</description></item></channel></rss>"#,
            Limits::default(),
        );
        assert_eq!(items[0].notes, "x y");
    }

    #[test]
    fn read_errors_are_io_errors() {
        struct Broken;
        impl std::io::Read for Broken {
            fn read(&mut self, _: &mut [u8]) -> std::io::Result<usize> {
                Err(std::io::Error::other("reset"))
            }
        }
        let r = parse(std::io::BufReader::new(Broken), Limits::default(), |_| Ok(()));
        assert!(matches!(r, Err(FeedError::Io(_))));
    }

    #[test]
    fn callback_errors_stop_parsing() {
        let r = parse(FEED.as_bytes(), Limits::default(), |_| Err("disk full".into()));
        assert!(matches!(r, Err(FeedError::Callback(e)) if e == "disk full"));
    }
}
