//! The on-card cache, so podcasts can be browsed without Wi-Fi.
//!
//! Each feed gets a directory named by a hash of its URL (8.3 names, which
//! every FAT driver handles) holding `INDEX.TSV` and one `Ennn.TXT` file of
//! show notes per episode:
//!
//! ```text
//! podcastplayer-x4-cache 1
//! title   <podcast title>
//! author  <author>
//! updated <unix seconds>
//! ep      <n> <published> <duration secs or empty> <title>
//! ```
//!
//! Fields are tab-separated; tabs and line breaks in values become spaces.

/// First line of every index file.
pub const MAGIC: &str = "podcastplayer-x4-cache 1";

/// One episode in an index.
#[derive(Clone, Debug, PartialEq)]
pub struct Entry {
    /// Number of the notes file (`E{n:03}.TXT`).
    pub n: u16,
    pub published: i64,
    pub duration_secs: Option<u32>,
    pub title: String,
}

/// A podcast's cached episodes, newest first.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Index {
    pub title: String,
    pub author: String,
    /// When the feed was last fetched (Unix seconds, 0 if the clock wasn't set).
    pub updated: i64,
    pub entries: Vec<Entry>,
}

/// Directory name for a feed: "F" and 7 hex digits of its URL's FNV-1a hash.
pub fn feed_dir_name(feed_url: &str) -> String {
    let mut h: u32 = 0x811c_9dc5;
    for b in feed_url.trim().bytes() {
        h ^= b as u32;
        h = h.wrapping_mul(0x0100_0193);
    }
    format!("F{:07X}", h & 0x0fff_ffff)
}

/// File name of an episode's notes.
pub fn notes_file_name(n: u16) -> String {
    format!("E{n:03}.TXT")
}

fn clean(s: &str) -> String {
    s.chars().map(|c| if c == '\t' || c == '\n' || c == '\r' { ' ' } else { c }).collect()
}

impl Index {
    /// Sorts episodes newest first. Undated episodes keep feed order, last.
    pub fn sort(&mut self) {
        self.entries.sort_by(|a, b| match (a.published, b.published) {
            (0, 0) => a.n.cmp(&b.n),
            (0, _) => std::cmp::Ordering::Greater,
            (_, 0) => std::cmp::Ordering::Less,
            (x, y) => y.cmp(&x).then(a.n.cmp(&b.n)),
        });
    }

    pub fn encode(&self) -> String {
        let mut out = String::new();
        out.push_str(MAGIC);
        out.push('\n');
        out.push_str(&format!("title\t{}\nauthor\t{}\nupdated\t{}\n", clean(&self.title), clean(&self.author), self.updated));
        for e in &self.entries {
            let dur = e.duration_secs.map(|d| d.to_string()).unwrap_or_default();
            out.push_str(&format!("ep\t{}\t{}\t{}\t{}\n", e.n, e.published, dur, clean(&e.title)));
        }
        out
    }

    /// Reads an index; `None` if it isn't one (or is from another version).
    pub fn decode(text: &str) -> Option<Index> {
        let mut lines = text.lines();
        if lines.next()? != MAGIC {
            return None;
        }
        let mut index = Index::default();
        for line in lines {
            let mut f = line.split('\t');
            match f.next() {
                Some("title") => index.title = f.next().unwrap_or("").to_string(),
                Some("author") => index.author = f.next().unwrap_or("").to_string(),
                Some("updated") => index.updated = f.next().and_then(|v| v.parse().ok()).unwrap_or(0),
                Some("ep") => {
                    let n = f.next()?.parse().ok()?;
                    let published = f.next()?.parse().ok()?;
                    let duration_secs = f.next()?.parse().ok();
                    let title = f.next().unwrap_or("").to_string();
                    index.entries.push(Entry { n, published, duration_secs, title });
                }
                _ => {}
            }
        }
        Some(index)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trips() {
        let mut index = Index {
            title: "My\tShow".into(),
            author: "Jane".into(),
            updated: 1_700_000_000,
            entries: vec![
                Entry { n: 0, published: 0, duration_secs: None, title: "Undated".into() },
                Entry { n: 1, published: 100, duration_secs: Some(60), title: "Old\nline".into() },
                Entry { n: 2, published: 200, duration_secs: Some(90), title: "New".into() },
            ],
        };
        index.sort();
        let decoded = Index::decode(&index.encode()).unwrap();
        assert_eq!(decoded.title, "My Show");
        let titles: Vec<_> = decoded.entries.iter().map(|e| e.title.as_str()).collect();
        assert_eq!(titles, vec!["New", "Old line", "Undated"]);
        assert_eq!(decoded.entries[0].duration_secs, Some(90));
        assert_eq!(decoded.entries[2].duration_secs, None);
    }

    #[test]
    fn rejects_other_files() {
        assert!(Index::decode("hello").is_none());
    }

    #[test]
    fn dir_names_are_short_and_stable() {
        let a = feed_dir_name("https://example.com/feed.xml");
        assert_eq!(a.len(), 8);
        assert_eq!(a, feed_dir_name(" https://example.com/feed.xml "));
        assert_ne!(a, feed_dir_name("https://example.com/other.xml"));
        assert_eq!(notes_file_name(7), "E007.TXT");
    }
}
