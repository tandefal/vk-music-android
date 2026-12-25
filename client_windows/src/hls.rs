//! VK gives a few tracks only as an HLS playlist, often with encrypted parts. The parts are joined into one plain file, which
//! `<audio>` plays and «Загрузки» can keep.

use crate::audio::Link;
use crate::model::{Error, Result};
use crate::{net, re};
use aes::cipher::{BlockDecryptMut, KeyIvInit, block_padding::Pkcs7};
use futures_util::{StreamExt, TryStreamExt, stream};
use reqwest::Url;
use std::collections::HashMap;

#[derive(Debug, Default, Clone, PartialEq)]
struct Part {
    link: String,
    /// Where the key is and the vector the part starts with.
    key: Option<(String, u128)>,
}

pub async fn join(link: &Link) -> Result<Vec<u8>> {
    let mut base = link.url.clone();
    let mut playlist = String::from_utf8_lossy(&fetch(link, &base).await?).into_owned();
    if let Some(variant) = best_variant(&playlist) {
        base = resolve(link, &base, &variant)?;
        playlist = String::from_utf8_lossy(&fetch(link, &base).await?).into_owned();
    }
    let parts = parse(&playlist).ok_or_else(|| Error::fault("VK отдаёт этот трек в неизвестном виде"))?;
    let mut keys: HashMap<String, [u8; 16]> = HashMap::new();
    for (key, _) in parts.iter().filter_map(|part| part.key.as_ref()) {
        if !keys.contains_key(key) {
            let body = fetch(link, &resolve(link, &base, key)?).await?;
            keys.insert(key.clone(), body.try_into().map_err(|_| Error::fault("Неверный ключ трека"))?);
        }
    }
    let bodies = parts.into_iter().map(|part| fetch_part(link, &base, &keys, part));
    let bodies: Vec<Vec<u8>> = stream::iter(bodies).buffered(6).try_collect().await?;
    let whole = bodies.concat();
    Ok(if whole.first() == Some(&0x47) { demux(&whole).ok_or_else(|| Error::fault("В треке не нашлось звука"))? } else { whole })
}

async fn fetch_part(link: &Link, base: &Url, keys: &HashMap<String, [u8; 16]>, part: Part) -> Result<Vec<u8>> {
    let body = fetch(link, &resolve(link, base, &part.link)?).await?;
    match &part.key {
        Some((key, vector)) => decrypt(body, &keys[key], *vector),
        None => Ok(body),
    }
}

async fn fetch(link: &Link, url: &Url) -> Result<Vec<u8>> {
    let response = net::get(&link.http, url, link.hosts, &link.agent, None).await?;
    if response.status() != 200 {
        return Err(Error::fault("Часть трека недоступна"));
    }
    net::read(response, 50_000_000).await
}

fn resolve(link: &Link, base: &Url, part: &str) -> Result<Url> {
    base.join(part).ok().and_then(|url| net::allowed(url.as_str(), link.hosts)).ok_or_else(|| Error::fault("Часть трека лежит на чужом сервере"))
}

/// The variant with the best sound, when the playlist lists variants and not parts.
fn best_variant(playlist: &str) -> Option<String> {
    let mut best: Option<(u64, String)> = None;
    let mut lines = playlist.lines().map(str::trim);
    while let Some(line) = lines.next() {
        if let Some(attributes) = line.strip_prefix("#EXT-X-STREAM-INF:") {
            let bandwidth = re!(r"(?:^|,)BANDWIDTH=(\d+)").captures(attributes).and_then(|found| found[1].parse().ok()).unwrap_or(0);
            let link = lines.find(|line| !line.is_empty() && !line.starts_with('#'))?;
            if best.as_ref().is_none_or(|(known, _)| bandwidth > *known) {
                best = Some((bandwidth, link.to_owned()));
            }
        }
    }
    best.map(|(_, link)| link)
}

/// None for playlists whose parts do not join into one valid file: live ones, with breaks, byte ranges or another cipher.
fn parse(playlist: &str) -> Option<Vec<Part>> {
    if !playlist.trim_start().starts_with("#EXTM3U") || !playlist.contains("#EXT-X-ENDLIST") {
        return None;
    }
    let mut parts = Vec::new();
    let mut key: Option<(String, Option<u128>)> = None;
    let mut number: u128 = 0;
    for line in playlist.lines().map(str::trim).filter(|line| !line.is_empty()) {
        let quoted = |name: &str| line.split(&format!("{name}=\"")).nth(1).and_then(|rest| rest.split('"').next()).map(str::to_owned);
        if let Some(first) = line.strip_prefix("#EXT-X-MEDIA-SEQUENCE:") {
            number = first.parse().ok()?;
        } else if line.starts_with("#EXT-X-KEY:") {
            key = match re!("METHOD=([A-Z0-9-]+)").captures(line)?.get(1)?.as_str() {
                "NONE" => None,
                "AES-128" => {
                    let vector = re!("IV=0[xX]([0-9a-fA-F]{1,32})").captures(line).and_then(|found| u128::from_str_radix(&found[1], 16).ok());
                    Some((quoted("URI")?, vector))
                }
                _ => return None,
            };
        } else if line.starts_with("#EXT-X-MAP:") && parts.is_empty() {
            parts.push(Part { link: quoted("URI")?, key: None });
        } else if ["#EXT-X-MAP:", "#EXT-X-DISCONTINUITY", "#EXT-X-BYTERANGE", "#EXT-X-GAP"].iter().any(|tag| line.starts_with(tag)) {
            return None;
        } else if !line.starts_with('#') {
            // Without a vector of its own a part starts with its number.
            parts.push(Part { link: line.to_owned(), key: key.clone().map(|(key, vector)| (key, vector.unwrap_or(number))) });
            number += 1;
        }
    }
    (!parts.is_empty()).then_some(parts)
}

fn decrypt(mut body: Vec<u8>, key: &[u8; 16], vector: u128) -> Result<Vec<u8>> {
    let cipher = cbc::Decryptor::<aes::Aes128>::new(key.into(), &vector.to_be_bytes().into());
    let length = cipher.decrypt_padded_mut::<Pkcs7>(&mut body).map_err(|_| Error::fault("Часть трека не расшифровалась"))?.len();
    body.truncate(length);
    Ok(body)
}

/// The first MP3 or AAC stream of an MPEG transport stream, whose packets are 188 bytes each.
fn demux(stream: &[u8]) -> Option<Vec<u8>> {
    let word = |bytes: &[u8], at: usize, mask: u8| Some(u16::from_be_bytes([bytes.get(at)? & mask, *bytes.get(at + 1)?]));
    let (mut program, mut audio) = (None, None);
    let mut sound = Vec::new();
    for packet in stream.chunks_exact(188) {
        if packet[0] != 0x47 {
            return None;
        }
        let (starts, id, control) = (packet[1] & 0x40 != 0, word(packet, 1, 0x1F)?, packet[3] >> 4 & 3);
        // The adaptation field, when there is one, stands before the payload.
        let from = if control & 2 != 0 { 5 + packet[4] as usize } else { 4 };
        let Some(payload) = packet.get(from..).filter(|payload| control & 1 != 0 && !payload.is_empty()) else { continue };
        let table = || payload.get(1 + payload[0] as usize..);
        if id == 0 && starts {
            // The list of programs: the number and the id of each one's own table.
            program = table()?.get(8..)?.chunks_exact(4).find(|entry| entry[..2] != [0, 0]).and_then(|entry| word(entry, 2, 0x1F));
        } else if Some(id) == program && starts && audio.is_none() {
            let table = table()?;
            let end = (3 + word(table, 1, 0x0F)? as usize).saturating_sub(4).min(table.len());
            let mut at = 12 + word(table, 10, 0x0F)? as usize;
            while audio.is_none() && at + 5 <= end {
                if matches!(table[at], 0x03 | 0x04 | 0x0F) {
                    audio = word(table, at + 1, 0x1F);
                }
                at += 5 + word(table, at + 3, 0x0F)? as usize;
            }
        } else if Some(id) == audio {
            let header = if starts { 9 + *payload.get(8)? as usize } else { 0 };
            sound.extend_from_slice(payload.get(header..)?);
        }
    }
    (!sound.is_empty()).then_some(sound)
}

#[cfg(test)]
mod tests {
    use super::*;
    use aes::cipher::BlockEncryptMut;

    #[test]
    fn reads_a_playlist_with_keys() {
        let playlist = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:3\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.pub?a=1\"\n#EXTINF:5,\nseg-1.ts\n\
            #EXT-X-KEY:METHOD=NONE\n#EXTINF:5,\nseg-2.ts\n#EXT-X-KEY:METHOD=AES-128,URI=\"k2\",IV=0x0A\n#EXTINF:5,\nseg-3.ts\n#EXT-X-ENDLIST";
        let part = |link: &str, key: Option<(&str, u128)>| Part { link: link.into(), key: key.map(|(key, vector)| (key.into(), vector)) };
        assert_eq!(parse(playlist).unwrap(), [part("seg-1.ts", Some(("key.pub?a=1", 3))), part("seg-2.ts", None), part("seg-3.ts", Some(("k2", 10)))]);
        assert_eq!(parse("#EXTM3U\n#EXTINF:5,\na.ts"), None, "a live stream");
        assert_eq!(parse("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"\na.ts\n#EXT-X-ENDLIST"), None, "DRM");
    }

    #[test]
    fn takes_the_best_variant() {
        let playlist = "#EXTM3U\n#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=9,BANDWIDTH=128000\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=320000\nhigh.m3u8\n";
        assert_eq!(best_variant(playlist).as_deref(), Some("high.m3u8"));
        assert_eq!(best_variant("#EXTM3U\n#EXTINF:5,\na.ts\n"), None);
    }

    /// A packet of the stream `id`, stuffed to 188 bytes by an adaptation field.
    fn packet(id: u16, starts: bool, payload: &[u8]) -> Vec<u8> {
        let stuffing = 183 - payload.len();
        let mut packet = vec![0x47, (id >> 8) as u8 | if starts { 0x40 } else { 0 }, id as u8, 0x30, stuffing as u8];
        packet.extend(std::iter::repeat_n(0xFF, stuffing));
        packet.extend(payload);
        packet
    }

    #[test]
    fn takes_the_sound_out_of_a_transport_stream() {
        // A pointer byte, then a table: its id and length, five bytes of header, the entries and four bytes of checksum.
        let programs = [&[0, 0x00, 0xB0, 13, 0, 1, 0xC1, 0, 0, 0, 1, 0xE1, 0x00][..], &[0; 4]].concat();
        let streams = [&[0, 0x02, 0xB0, 23, 0, 1, 0xC1, 0, 0, 0xE1, 0x01, 0xF0, 0, 0x1B, 0xE1, 0x02, 0xF0, 0, 0x0F, 0xE1, 0x01, 0xF0, 0][..], &[0; 4]].concat();
        let start = [&[0, 0, 1, 0xC0, 0, 0, 0x80, 0x80, 5, 1, 2, 3, 4, 5][..], b"\xFF\xF1first "].concat();
        let part = [packet(0, true, &programs), packet(0x100, true, &streams), packet(0x102, true, b"video"), packet(0x101, true, &start), packet(0x101, false, b"second")];
        assert_eq!(demux(&part.concat()).unwrap(), b"\xFF\xF1first second");
        assert_eq!(demux(&packet(0, true, &programs)), None, "no sound");
        assert_eq!(demux(&[0; 188]), None, "not a transport stream");
    }

    #[test]
    fn decrypts_a_part() {
        let key = [7u8; 16];
        let sealed = cbc::Encryptor::<aes::Aes128>::new(&key.into(), &3u128.to_be_bytes().into()).encrypt_padded_vec_mut::<Pkcs7>(b"ID3 the sound of a part");
        assert_eq!(decrypt(sealed.clone(), &key, 3).unwrap(), b"ID3 the sound of a part");
        assert!(decrypt(sealed[..15].to_vec(), &key, 3).is_err());
    }
}
