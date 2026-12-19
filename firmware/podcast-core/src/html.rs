//! Show notes arrive as HTML. The X4 shows them as plain text: tags are
//! dropped, block elements become line breaks, list items get a bullet, and
//! entities are decoded.

/// Converts an HTML fragment to plain text with `\n` between paragraphs.
pub fn to_text(html: &str) -> String {
    let mut out = String::with_capacity(html.len().min(16 * 1024));
    let mut rest = html;
    while let Some(lt) = rest.find('<') {
        push_text(&mut out, &rest[..lt]);
        let after = &rest[lt + 1..];
        // Comments can contain '>'.
        if let Some(body) = after.strip_prefix("!--") {
            rest = body.find("-->").map_or("", |end| &body[end + 3..]);
            continue;
        }
        let Some(gt) = after.find('>') else {
            // A stray '<' with no tag after it: keep it as text.
            push_text(&mut out, "<");
            rest = after;
            continue;
        };
        let tag = &after[..gt];
        rest = &after[gt + 1..];
        let name: String = tag
            .trim_start_matches('/')
            .chars()
            .take_while(|c| c.is_ascii_alphanumeric())
            .map(|c| c.to_ascii_lowercase())
            .collect();
        // Skip the contents of elements that never hold readable text.
        if !tag.starts_with('/') && (name == "script" || name == "style") {
            let close = format!("</{name}");
            let lower = rest.to_ascii_lowercase();
            rest = lower.find(&close).map_or("", |i| {
                let r = &rest[i..];
                r.find('>').map_or("", |g| &r[g + 1..])
            });
            continue;
        }
        match name.as_str() {
            "br" => newline(&mut out, 1),
            "p" | "div" | "h1" | "h2" | "h3" | "h4" | "h5" | "h6" | "ul" | "ol" | "blockquote" | "pre"
            | "table" | "tr" | "hr" => newline(&mut out, 2),
            "li" if !tag.starts_with('/') => {
                newline(&mut out, 1);
                out.push_str("- ");
            }
            "li" => newline(&mut out, 1),
            _ => {}
        }
    }
    push_text(&mut out, rest);
    let trimmed = out.trim_end();
    trimmed.to_string()
}

/// Appends text, decoding entities and collapsing whitespace as a browser would.
fn push_text(out: &mut String, text: &str) {
    let decoded = decode_entities(text);
    for c in decoded.chars() {
        if c.is_whitespace() && c != '\u{a0}' {
            if !(out.is_empty() || out.ends_with(' ') || out.ends_with('\n')) {
                out.push(' ');
            }
        } else {
            out.push(if c == '\u{a0}' { ' ' } else { c });
        }
    }
}

/// Ends the current line, so that there are `count` line breaks in a row
/// (2 = a blank line between paragraphs). Never starts the text with breaks.
fn newline(out: &mut String, count: usize) {
    while out.ends_with(' ') {
        out.pop();
    }
    if out.is_empty() {
        return;
    }
    let have = out.chars().rev().take_while(|&c| c == '\n').count();
    for _ in have..count {
        out.push('\n');
    }
}

/// Decodes `&amp;`-style entities: the common named ones plus numeric ones.
pub fn decode_entities(s: &str) -> String {
    if !s.contains('&') {
        return s.to_string();
    }
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(amp) = rest.find('&') {
        out.push_str(&rest[..amp]);
        let after = &rest[amp + 1..];
        let end = after.find(';').filter(|&i| i <= 10);
        let decoded = end.and_then(|i| entity(&after[..i]));
        match (end, decoded) {
            (Some(i), Some(c)) => {
                out.push(c);
                rest = &after[i + 1..];
            }
            _ => {
                out.push('&');
                rest = after;
            }
        }
    }
    out.push_str(rest);
    out
}

fn entity(name: &str) -> Option<char> {
    if let Some(num) = name.strip_prefix('#') {
        let code = match num.strip_prefix(['x', 'X']) {
            Some(hex) => u32::from_str_radix(hex, 16).ok()?,
            None => num.parse().ok()?,
        };
        return char::from_u32(code);
    }
    Some(match name {
        "amp" => '&',
        "lt" => '<',
        "gt" => '>',
        "quot" => '"',
        "apos" => '\'',
        "nbsp" => '\u{a0}',
        "ndash" => '\u{2013}',
        "mdash" => '\u{2014}',
        "hellip" => '\u{2026}',
        "lsquo" => '\u{2018}',
        "rsquo" => '\u{2019}',
        "ldquo" => '\u{201c}',
        "rdquo" => '\u{201d}',
        "bull" => '\u{2022}',
        "middot" => '\u{b7}',
        "copy" => '\u{a9}',
        "reg" => '\u{ae}',
        "trade" => '\u{2122}',
        "eacute" => '\u{e9}',
        "egrave" => '\u{e8}',
        "agrave" => '\u{e0}',
        "ccedil" => '\u{e7}',
        _ => return None,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn paragraphs_and_breaks() {
        let html = "<p>Hello <b>world</b>.</p><p>Second&nbsp;line<br/>third</p>";
        assert_eq!(to_text(html), "Hello world.\n\nSecond line\nthird");
    }

    #[test]
    fn lists_get_bullets() {
        let html = "<ul>\n <li>One</li>\n <li>Two &amp; three</li>\n</ul>";
        assert_eq!(to_text(html), "- One\n- Two & three");
    }

    #[test]
    fn drops_scripts_comments_and_collapses_space() {
        let html = "A<!-- <p>x</p> -->  B<script>var a = '<p>';</script>\n\n C";
        assert_eq!(to_text(html), "A B C");
    }

    #[test]
    fn plain_text_passes_through() {
        assert_eq!(to_text("Just text, 5 < 6"), "Just text, 5 < 6");
    }

    #[test]
    fn numeric_entities() {
        assert_eq!(decode_entities("&#8217;&#x2014;&bogus;&"), "\u{2019}\u{2014}&bogus;&");
    }
}
