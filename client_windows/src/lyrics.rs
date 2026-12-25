use crate::re;
use serde::{Deserialize, Serialize};

/// A line of a song; `start` is in milliseconds, and a pause in the singing is an empty line.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Line {
    pub text: String,
    pub start: Option<u64>,
}

pub type Lyrics = Vec<Line>;

/// The LRC format, or plain words when there are no times; None when nothing is left.
pub fn parse(text: &str) -> Option<Lyrics> {
    lrc(text).or_else(|| {
        let text = text.trim();
        (!text.is_empty()).then(|| text.lines().map(|line| Line { text: line.trim().into(), start: None }).collect())
    })
}

/// "[mm:ss.xx]words"; a line sung more than once has several times.
fn lrc(text: &str) -> Option<Lyrics> {
    let mut lines = Vec::new();
    for line in text.lines() {
        let mut rest = line.trim();
        let mut times = Vec::new();
        while let Some(time) = re!(r"^\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]").captures(rest) {
            let number = |at| time.get(at).map_or(0, |part| part.as_str().parse::<u64>().unwrap_or(0));
            let fraction = time.get(3).map_or("0", |part| part.as_str());
            times.push(number(1) * 60_000 + number(2) * 1000 + format!("{fraction:0<3}").parse::<u64>().unwrap_or(0));
            rest = &rest[time[0].len()..];
        }
        lines.extend(times.into_iter().map(|start| Line { text: rest.trim().into(), start: Some(start) }));
    }
    lines.sort_by_key(|line| line.start);
    lines.iter().any(|line| !line.text.is_empty()).then_some(lines)
}

#[test]
fn reads_lrc_and_plain_words() {
    let line = |text: &str, start| Line { text: text.into(), start };
    assert_eq!(parse("[ar:Кто-то]\n[00:12.5]Раз\n[01:02.03][00:01]Два").unwrap(), [line("Два", Some(1_000)), line("Раз", Some(12_500)), line("Два", Some(62_030))]);
    assert_eq!(parse("\nРаз\n\nДва\n").unwrap(), [line("Раз", None), line("", None), line("Два", None)]);
    assert_eq!(parse(" \n"), None);
}
