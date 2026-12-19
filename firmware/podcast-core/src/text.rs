//! Text layout for the X4's monospace fonts.
//!
//! The fonts cover ISO 8859-1 (Latin-1). Other characters are replaced with
//! a close ASCII spelling ("—" becomes "--", "“" becomes '"', "日本" becomes
//! "Ri Ben"), so titles in any script still show something readable.

/// Maps `s` to characters the Latin-1 fonts can draw.
pub fn to_latin1(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '\u{20}'..='\u{7e}' | '\u{a0}'..='\u{ff}' | '\n' => out.push(c),
            '\t' => out.push(' '),
            '\u{2018}' | '\u{2019}' | '\u{201a}' | '\u{2032}' => out.push('\''),
            '\u{201c}' | '\u{201d}' | '\u{201e}' | '\u{2033}' => out.push('"'),
            '\u{2013}' => out.push('-'),
            '\u{2014}' | '\u{2015}' => out.push_str("--"),
            '\u{2022}' | '\u{2023}' | '\u{25cf}' => out.push('\u{b7}'),
            '\u{2026}' => out.push_str("..."),
            c if c.is_control() => {}
            c => {
                let ascii = deunicode::deunicode_char(c).unwrap_or("?");
                // deunicode gives "" for combining marks and emoji modifiers.
                out.push_str(ascii);
            }
        }
    }
    out
}

/// Wraps `text` into lines of at most `width` characters. Existing line breaks
/// are kept; words longer than a line are split.
pub fn wrap(text: &str, width: usize) -> Vec<String> {
    let width = width.max(1);
    let mut lines = Vec::new();
    for para in text.split('\n') {
        let mut line = String::new();
        let mut len = 0;
        for word in para.split(' ').filter(|w| !w.is_empty()) {
            let mut word: Vec<char> = word.chars().collect();
            // Split words that can't fit on any line.
            while word.len() > width {
                if len > 0 {
                    lines.push(std::mem::take(&mut line));
                    len = 0;
                }
                lines.push(word[..width].iter().collect());
                word.drain(..width);
            }
            if word.is_empty() {
                continue;
            }
            let needed = if len == 0 { word.len() } else { len + 1 + word.len() };
            if needed > width {
                lines.push(std::mem::take(&mut line));
                len = 0;
            }
            if len > 0 {
                line.push(' ');
                len += 1;
            }
            line.extend(word.iter());
            len += word.len();
        }
        lines.push(line);
    }
    // Drop trailing empty lines.
    while lines.last().is_some_and(|l| l.is_empty()) {
        lines.pop();
    }
    lines
}

/// Shortens `s` to at most `width` characters, ending with "..." when cut.
pub fn ellipsize(s: &str, width: usize) -> String {
    let count = s.chars().count();
    if count <= width {
        return s.to_string();
    }
    if width <= 3 {
        return s.chars().take(width).collect();
    }
    let mut out: String = s.chars().take(width - 3).collect();
    out.truncate(out.trim_end().len());
    out.push_str("...");
    out
}

/// Number of pages of `per_page` lines needed for `lines` lines (at least 1).
pub fn page_count(lines: usize, per_page: usize) -> usize {
    lines.div_ceil(per_page.max(1)).max(1)
}

/// Formats a duration in seconds as "1 h 05 min" or "42 min".
pub fn format_duration(secs: u32) -> String {
    let mins = (secs + 30) / 60;
    if mins >= 60 {
        format!("{} h {:02} min", mins / 60, mins % 60)
    } else {
        format!("{mins} min")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn latin1_kept_and_others_folded() {
        assert_eq!(to_latin1("Café — “quoted” …"), "Café -- \"quoted\" ...");
        assert_eq!(to_latin1("Ωmega"), "Omega");
        assert_eq!(to_latin1("a\tb\u{7}c"), "a bc");
    }

    #[test]
    fn wraps_words() {
        assert_eq!(wrap("the quick brown fox", 9), vec!["the quick", "brown fox"]);
        assert_eq!(wrap("a\n\nb", 10), vec!["a", "", "b"]);
    }

    #[test]
    fn splits_long_words() {
        assert_eq!(wrap("ab abcdefghij", 4), vec!["ab", "abcd", "efgh", "ij"]);
    }

    #[test]
    fn ellipsizes() {
        assert_eq!(ellipsize("Hello world", 8), "Hello...");
        assert_eq!(ellipsize("Short", 8), "Short");
    }

    #[test]
    fn pages_and_durations() {
        assert_eq!(page_count(0, 10), 1);
        assert_eq!(page_count(21, 10), 3);
        assert_eq!(format_duration(3900), "1 h 05 min");
        assert_eq!(format_duration(2500), "42 min");
    }
}
