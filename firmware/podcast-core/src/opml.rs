//! Subscriptions: an OPML file (Profile → Export OPML in the Android app) or
//! a plain list of feed URLs, one per line.

use quick_xml::events::Event;
use quick_xml::Reader;

/// One podcast to follow.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Subscription {
    pub title: String,
    pub feed_url: String,
}

/// Reads every `<outline xmlUrl="…">` in an OPML document.
pub fn parse_opml(xml: &str) -> Vec<Subscription> {
    let mut reader = Reader::from_str(xml);
    let mut subs = Vec::new();
    loop {
        match reader.read_event() {
            Ok(Event::Start(e)) | Ok(Event::Empty(e)) if e.local_name().as_ref() == b"outline" => {
                let mut url = None;
                let mut title = None;
                let mut text = None;
                for attr in e.attributes().flatten() {
                    let value = attr
                        .decode_and_unescape_value(reader.decoder())
                        .map(|v| v.trim().to_string())
                        .unwrap_or_default();
                    match attr.key.local_name().as_ref() {
                        b"xmlUrl" | b"xmlurl" => url = Some(value),
                        b"title" => title = Some(value),
                        b"text" => text = Some(value),
                        _ => {}
                    }
                }
                if let Some(feed_url) = url.filter(|u| u.starts_with("http")) {
                    let title = title.filter(|t| !t.is_empty()).or(text).unwrap_or_default();
                    subs.push(Subscription { title, feed_url });
                }
            }
            Ok(Event::Eof) | Err(_) => break,
            _ => {}
        }
    }
    dedupe(subs)
}

/// Reads feed URLs, one per line. Blank lines and lines starting with `#` are
/// skipped; anything after the URL on a line is used as its title.
pub fn parse_feed_list(text: &str) -> Vec<Subscription> {
    let subs = text
        .lines()
        .map(str::trim)
        .filter(|l| l.starts_with("http"))
        .map(|l| {
            let (url, title) = l.split_once(char::is_whitespace).unwrap_or((l, ""));
            Subscription { title: title.trim().to_string(), feed_url: url.to_string() }
        })
        .collect();
    dedupe(subs)
}

fn dedupe(subs: Vec<Subscription>) -> Vec<Subscription> {
    let mut seen = std::collections::HashSet::new();
    subs.into_iter().filter(|s| seen.insert(s.feed_url.clone())).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_opml_outlines() {
        let xml = r#"<?xml version="1.0"?>
<opml version="2.0"><head><title>Subs</title></head><body>
  <outline text="Folder">
    <outline type="rss" text="Show &amp; Tell" xmlUrl="https://example.com/a.xml"/>
  </outline>
  <outline type="rss" text="B" title="Bee" xmlUrl="https://example.com/b.xml"></outline>
  <outline type="rss" text="dup" xmlUrl="https://example.com/b.xml"/>
  <outline text="no url"/>
</body></opml>"#;
        assert_eq!(
            parse_opml(xml),
            vec![
                Subscription { title: "Show & Tell".into(), feed_url: "https://example.com/a.xml".into() },
                Subscription { title: "Bee".into(), feed_url: "https://example.com/b.xml".into() },
            ]
        );
    }

    #[test]
    fn reads_feed_list() {
        let text = "# my feeds\nhttps://example.com/a.xml\n\n  https://example.com/b.xml  The B Show\nnot a url\n";
        let subs = parse_feed_list(text);
        assert_eq!(subs.len(), 2);
        assert_eq!(subs[1].title, "The B Show");
    }
}
