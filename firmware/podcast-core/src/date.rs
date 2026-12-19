//! RSS dates (RFC 822/2822, e.g. "Tue, 03 Jun 2025 09:00:00 GMT") and
//! iTunes durations ("1:02:03", "62:03" or seconds).

/// Parses an RFC 822 date to Unix seconds. Lenient: the weekday is optional,
/// seconds are optional, and the zone may be numeric or a common name.
pub fn parse_rfc822(s: &str) -> Option<i64> {
    let s = s.trim();
    let s = s.split_once(',').map_or(s, |(_, rest)| rest).trim();
    let mut parts = s.split_whitespace();
    let day: u32 = parts.next()?.parse().ok()?;
    let month = month_number(parts.next()?)?;
    let mut year: i64 = parts.next()?.parse().ok()?;
    if year < 100 {
        year += if year < 70 { 2000 } else { 1900 };
    }
    let time = parts.next().unwrap_or("00:00:00");
    let mut hms = time.split(':').map(|p| p.parse::<i64>());
    let h = hms.next()?.ok()?;
    let m = hms.next().unwrap_or(Ok(0)).ok()?;
    let sec = hms.next().unwrap_or(Ok(0)).ok()?;
    let offset = parts.next().map_or(0, zone_offset_secs);
    if !(1..=31).contains(&day) || h > 23 || m > 59 || sec > 60 {
        return None;
    }
    Some(days_from_civil(year, month, day) * 86_400 + h * 3600 + m * 60 + sec - offset)
}

fn month_number(s: &str) -> Option<u32> {
    let m = s.get(..3)?.to_ascii_lowercase();
    let months = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"];
    months.iter().position(|&x| x == m).map(|i| i as u32 + 1)
}

fn zone_offset_secs(z: &str) -> i64 {
    if let Some(sign) = z.chars().next().filter(|c| *c == '+' || *c == '-') {
        let digits: String = z[1..].chars().filter(|c| c.is_ascii_digit()).collect();
        if digits.len() == 4 {
            let h: i64 = digits[..2].parse().unwrap_or(0);
            let m: i64 = digits[2..].parse().unwrap_or(0);
            let off = h * 3600 + m * 60;
            return if sign == '-' { -off } else { off };
        }
        return 0;
    }
    let hours = match z.to_ascii_uppercase().as_str() {
        "EST" => -5,
        "EDT" => -4,
        "CST" => -6,
        "CDT" => -5,
        "MST" => -7,
        "MDT" => -6,
        "PST" => -8,
        "PDT" => -7,
        _ => 0,
    };
    hours * 3600
}

/// Days since 1970-01-01 (Howard Hinnant's algorithm).
fn days_from_civil(y: i64, m: u32, d: u32) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400;
    let m = m as i64;
    let doy = (153 * (if m > 2 { m - 3 } else { m + 9 }) + 2) / 5 + d as i64 - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

/// Unix seconds to (year, month, day).
pub fn civil_from_unix(secs: i64) -> (i64, u32, u32) {
    let z = secs.div_euclid(86_400) + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}

/// "2025-06-03", or "" for 0 (unknown).
pub fn format_date(secs: i64) -> String {
    if secs == 0 {
        return String::new();
    }
    let (y, m, d) = civil_from_unix(secs);
    format!("{y:04}-{m:02}-{d:02}")
}

/// Parses an `itunes:duration`: "1:02:03", "62:03" or plain seconds.
pub fn parse_duration(s: &str) -> Option<u32> {
    let s = s.trim();
    if s.is_empty() {
        return None;
    }
    let mut total: u32 = 0;
    for part in s.split(':') {
        let v: f64 = part.trim().parse().ok()?;
        total = total.checked_mul(60)?.checked_add(v as u32)?;
    }
    Some(total)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_rfc822() {
        assert_eq!(parse_rfc822("Thu, 01 Jan 1970 00:00:00 GMT"), Some(0));
        assert_eq!(parse_rfc822("Tue, 03 Jun 2025 09:00:00 +0000"), Some(1_748_941_200));
        assert_eq!(parse_rfc822("3 Jun 2025 05:00:00 -0400"), Some(1_748_941_200));
        assert_eq!(parse_rfc822("Tue, 03 Jun 2025 02:00 PDT"), Some(1_748_941_200));
        assert_eq!(parse_rfc822("garbage"), None);
    }

    #[test]
    fn round_trips_dates() {
        assert_eq!(format_date(1_748_941_200), "2025-06-03");
        assert_eq!(format_date(951_782_400), "2000-02-29");
        assert_eq!(format_date(0), "");
    }

    #[test]
    fn parses_durations() {
        assert_eq!(parse_duration("1:02:03"), Some(3723));
        assert_eq!(parse_duration("62:03"), Some(3723));
        assert_eq!(parse_duration("3723"), Some(3723));
        assert_eq!(parse_duration("3723.5"), Some(3723));
        assert_eq!(parse_duration("n/a"), None);
    }
}
