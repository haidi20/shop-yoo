//! Standard base64 for the optional logo bytes.
//!
//! The transfer format is ours and the only binary value is the store logo,
//! so a small dependency-free codec is enough on the Android build.

/// Standard alphabet base64, no line breaks.
pub fn encode(data: &[u8]) -> String {
    const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(data.len().div_ceil(3) * 4);
    for chunk in data.chunks(3) {
        let a = chunk[0] as u32;
        let b = chunk.get(1).copied().unwrap_or(0) as u32;
        let c = chunk.get(2).copied().unwrap_or(0) as u32;
        let triple = (a << 16) | (b << 8) | c;
        out.push(ALPHABET[(triple >> 18) as usize & 63] as char);
        out.push(ALPHABET[(triple >> 12) as usize & 63] as char);
        out.push(if chunk.len() > 1 {
            ALPHABET[(triple >> 6) as usize & 63] as char
        } else {
            '='
        });
        out.push(if chunk.len() > 2 {
            ALPHABET[triple as usize & 63] as char
        } else {
            '='
        });
    }
    out
}

/// Decodes the standard base64 alphabet; padding must be correct.
pub fn decode(text: &str) -> Option<Vec<u8>> {
    fn value(byte: u8) -> Option<u32> {
        match byte {
            b'A'..=b'Z' => Some(u32::from(byte - b'A')),
            b'a'..=b'z' => Some(u32::from(byte - b'a') + 26),
            b'0'..=b'9' => Some(u32::from(byte - b'0') + 52),
            b'+' => Some(62),
            b'/' => Some(63),
            _ => None,
        }
    }
    let bytes = text.as_bytes();
    if !bytes.len().is_multiple_of(4) {
        return None;
    }
    let mut out = Vec::with_capacity(bytes.len() / 4 * 3);
    let chunks = bytes.chunks(4);
    let chunk_count = chunks.len();
    for (index, chunk) in chunks.enumerate() {
        let mut triple = 0u32;
        let mut padding = 0;
        for &byte in chunk {
            triple <<= 6;
            if byte == b'=' {
                padding += 1;
            } else {
                if padding > 0 {
                    return None;
                }
                triple |= value(byte)?;
            }
        }
        if padding > 2 {
            return None;
        }
        // Padding only belongs to the last chunk of the input.
        if padding > 0 && index + 1 != chunk_count {
            return None;
        }
        out.push((triple >> 16) as u8);
        if padding < 2 {
            out.push((triple >> 8) as u8);
        }
        if padding < 1 {
            out.push(triple as u8);
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::{decode, encode};

    #[test]
    fn round_trips_every_padding_length() {
        for length in 0..10 {
            let data: Vec<u8> = (0..length)
                .map(|value| (value as u8).wrapping_mul(37).wrapping_add(11))
                .collect();
            assert_eq!(decode(&encode(&data)), Some(data));
        }
    }

    #[test]
    fn known_vectors() {
        assert_eq!(encode(b"foo"), "Zm9v");
        assert_eq!(encode(b"fo"), "Zm8=");
        assert_eq!(encode(b"f"), "Zg==");
        assert_eq!(decode("Zm9vYmFy"), Some(b"foobar".to_vec()));
    }

    #[test]
    fn rejects_bad_padding_and_alphabet() {
        assert_eq!(decode("Zg="), None);
        assert_eq!(decode("Z==="), None);
        // Padding only belongs at the end of the input.
        // Padding anywhere but the end of the input is rejected.
        assert_eq!(decode("Zg==Zg=="), None);
        assert_eq!(decode("Zg=A"), None);
        assert_eq!(decode("Zg-_"), None);
    }
}
