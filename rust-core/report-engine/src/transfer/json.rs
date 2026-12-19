//! Minimal JSON reader and writer for the JSONL transfer format.
//!
//! The format is ours, so a small strict parser is enough and keeps the crate
//! free of a serde dependency on the Android build. Only the subset the file
//! uses is supported: objects, arrays, strings, integers, decimals, booleans,
//! and null. Numbers keep their integer and decimal forms apart so a money
//! field never goes through a float.

/// One parsed JSON value.
#[derive(Debug, Clone, PartialEq)]
pub enum JsonValue {
    /// `null`.
    Null,
    /// `true` or `false`.
    Bool(bool),
    /// A number without a fraction or exponent, kept exact.
    Integer(i64),
    /// A number with a fraction or exponent.
    Decimal(f64),
    /// A string, already unescaped.
    String(String),
    /// An array.
    Array(Vec<JsonValue>),
    /// An object; order is preserved and duplicate keys are rejected.
    Object(Vec<(String, JsonValue)>),
}

impl JsonValue {
    /// Looks up a key of an object.
    pub fn get(&self, key: &str) -> Option<&JsonValue> {
        match self {
            Self::Object(fields) => fields
                .iter()
                .find(|(name, _)| name == key)
                .map(|(_, value)| value),
            _ => None,
        }
    }

    /// Field as a string.
    pub fn as_str(&self) -> Option<&str> {
        match self {
            Self::String(value) => Some(value),
            _ => None,
        }
    }

    /// Field as an exact integer.
    pub fn as_i64(&self) -> Option<i64> {
        match self {
            Self::Integer(value) => Some(*value),
            _ => None,
        }
    }

    /// Field as a boolean.
    pub fn as_bool(&self) -> Option<bool> {
        match self {
            Self::Bool(value) => Some(*value),
            _ => None,
        }
    }

    /// Field as a floating number; integers are accepted too.
    pub fn as_f64(&self) -> Option<f64> {
        match self {
            Self::Integer(value) => Some(*value as f64),
            Self::Decimal(value) => Some(*value),
            _ => None,
        }
    }

    /// Field as an array.
    pub fn as_array(&self) -> Option<&[JsonValue]> {
        match self {
            Self::Array(values) => Some(values),
            _ => None,
        }
    }
}

/// Parses one JSON value; trailing whitespace is allowed, anything else is not.
pub fn parse(text: &str) -> Result<JsonValue, String> {
    let mut parser = Parser {
        bytes: text.as_bytes(),
        index: 0,
    };
    let value = parser.value(0)?;
    parser.whitespace();
    if parser.index != parser.bytes.len() {
        return Err("trailing characters".to_string());
    }
    Ok(value)
}

/// Maximum nesting accepted; the format is two levels deep.
const MAX_DEPTH: usize = 16;

struct Parser<'a> {
    bytes: &'a [u8],
    index: usize,
}

impl Parser<'_> {
    fn whitespace(&mut self) {
        while matches!(self.bytes.get(self.index), Some(b' ' | b'\t')) {
            self.index += 1;
        }
    }

    fn value(&mut self, depth: usize) -> Result<JsonValue, String> {
        if depth > MAX_DEPTH {
            return Err("nesting too deep".to_string());
        }
        self.whitespace();
        match self.bytes.get(self.index) {
            Some(b'{') => self.object(depth),
            Some(b'[') => self.array(depth),
            Some(b'"') => Ok(JsonValue::String(self.string()?)),
            Some(b't') => self.literal("true", JsonValue::Bool(true)),
            Some(b'f') => self.literal("false", JsonValue::Bool(false)),
            Some(b'n') => self.literal("null", JsonValue::Null),
            Some(b'-' | b'0'..=b'9') => self.number(),
            Some(_) => Err("unexpected character".to_string()),
            None => Err("unexpected end of line".to_string()),
        }
    }

    fn literal(&mut self, text: &str, value: JsonValue) -> Result<JsonValue, String> {
        if self.bytes[self.index..].starts_with(text.as_bytes()) {
            self.index += text.len();
            Ok(value)
        } else {
            Err("invalid literal".to_string())
        }
    }

    fn object(&mut self, depth: usize) -> Result<JsonValue, String> {
        self.index += 1;
        let mut fields: Vec<(String, JsonValue)> = Vec::new();
        self.whitespace();
        if self.bytes.get(self.index) == Some(&b'}') {
            self.index += 1;
            return Ok(JsonValue::Object(fields));
        }
        loop {
            self.whitespace();
            if self.bytes.get(self.index) != Some(&b'"') {
                return Err("object key must be a string".to_string());
            }
            let key = self.string()?;
            if fields.iter().any(|(name, _)| name == &key) {
                return Err(format!("duplicate key {key}"));
            }
            self.whitespace();
            if self.bytes.get(self.index) != Some(&b':') {
                return Err("expected ':'".to_string());
            }
            self.index += 1;
            let value = self.value(depth + 1)?;
            fields.push((key, value));
            self.whitespace();
            match self.bytes.get(self.index) {
                Some(b',') => self.index += 1,
                Some(b'}') => {
                    self.index += 1;
                    return Ok(JsonValue::Object(fields));
                }
                _ => return Err("expected ',' or '}'".to_string()),
            }
        }
    }

    fn array(&mut self, depth: usize) -> Result<JsonValue, String> {
        self.index += 1;
        let mut values = Vec::new();
        self.whitespace();
        if self.bytes.get(self.index) == Some(&b']') {
            self.index += 1;
            return Ok(JsonValue::Array(values));
        }
        loop {
            values.push(self.value(depth + 1)?);
            self.whitespace();
            match self.bytes.get(self.index) {
                Some(b',') => self.index += 1,
                Some(b']') => {
                    self.index += 1;
                    return Ok(JsonValue::Array(values));
                }
                _ => return Err("expected ',' or ']'".to_string()),
            }
        }
    }

    fn string(&mut self) -> Result<String, String> {
        self.index += 1;
        let mut out = String::new();
        loop {
            let Some(&byte) = self.bytes.get(self.index) else {
                return Err("unterminated string".to_string());
            };
            match byte {
                b'"' => {
                    self.index += 1;
                    return Ok(out);
                }
                b'\\' => {
                    self.index += 1;
                    let Some(&escape) = self.bytes.get(self.index) else {
                        return Err("unterminated escape".to_string());
                    };
                    self.index += 1;
                    match escape {
                        b'"' => out.push('"'),
                        b'\\' => out.push('\\'),
                        b'/' => out.push('/'),
                        b'b' => out.push('\u{8}'),
                        b'f' => out.push('\u{c}'),
                        b'n' => out.push('\n'),
                        b'r' => out.push('\r'),
                        b't' => out.push('\t'),
                        b'u' => {
                            let unit = self.hex4()?;
                            let character = if (0xD800..0xDC00).contains(&unit) {
                                // High surrogate: a low one must follow.
                                if self.bytes.get(self.index) != Some(&b'\\')
                                    || self.bytes.get(self.index + 1) != Some(&b'u')
                                {
                                    return Err("unpaired surrogate".to_string());
                                }
                                self.index += 2;
                                let low = self.hex4()?;
                                if !(0xDC00..0xE000).contains(&low) {
                                    return Err("unpaired surrogate".to_string());
                                }
                                let code = 0x10000
                                    + ((u32::from(unit) - 0xD800) << 10)
                                    + (u32::from(low) - 0xDC00);
                                char::from_u32(code)
                            } else {
                                char::from_u32(u32::from(unit))
                            };
                            out.push(character.ok_or("invalid escape")?);
                        }
                        _ => return Err("invalid escape".to_string()),
                    }
                }
                0..=0x1F => return Err("control character in string".to_string()),
                _ => {
                    // Copy one whole UTF-8 sequence.
                    let rest = std::str::from_utf8(&self.bytes[self.index..])
                        .map_err(|_| "invalid utf-8".to_string())?;
                    let character = rest.chars().next().ok_or("invalid utf-8")?;
                    out.push(character);
                    self.index += character.len_utf8();
                }
            }
        }
    }

    fn hex4(&mut self) -> Result<u16, String> {
        let digits = self
            .bytes
            .get(self.index..self.index + 4)
            .ok_or("short unicode escape")?;
        let text = std::str::from_utf8(digits).map_err(|_| "bad unicode escape")?;
        let value = u16::from_str_radix(text, 16).map_err(|_| "bad unicode escape")?;
        self.index += 4;
        Ok(value)
    }

    fn number(&mut self) -> Result<JsonValue, String> {
        let start = self.index;
        if self.bytes.get(self.index) == Some(&b'-') {
            self.index += 1;
        }
        // JSON forbids leading zeros: `01` is not a number.
        if self.bytes.get(self.index) == Some(&b'0') {
            self.index += 1;
            if matches!(self.bytes.get(self.index), Some(b'0'..=b'9')) {
                return Err("leading zero".to_string());
            }
        }
        while matches!(self.bytes.get(self.index), Some(b'0'..=b'9')) {
            self.index += 1;
        }
        let mut decimal = false;
        if self.bytes.get(self.index) == Some(&b'.') {
            decimal = true;
            self.index += 1;
            if !matches!(self.bytes.get(self.index), Some(b'0'..=b'9')) {
                return Err("missing fraction digits".to_string());
            }
            while matches!(self.bytes.get(self.index), Some(b'0'..=b'9')) {
                self.index += 1;
            }
        }
        if matches!(self.bytes.get(self.index), Some(b'e' | b'E')) {
            decimal = true;
            self.index += 1;
            if matches!(self.bytes.get(self.index), Some(b'+' | b'-')) {
                self.index += 1;
            }
            if !matches!(self.bytes.get(self.index), Some(b'0'..=b'9')) {
                return Err("missing exponent digits".to_string());
            }
            while matches!(self.bytes.get(self.index), Some(b'0'..=b'9')) {
                self.index += 1;
            }
        }
        let text = std::str::from_utf8(&self.bytes[start..self.index])
            .map_err(|_| "bad number".to_string())?;
        if decimal {
            text.parse::<f64>()
                .map(JsonValue::Decimal)
                .map_err(|_| "bad number".to_string())
        } else {
            text.parse::<i64>()
                .map(JsonValue::Integer)
                .map_err(|_| "number out of range".to_string())
        }
    }
}

/// Appends `text` as a quoted JSON string.
pub fn write_string(out: &mut String, text: &str) {
    out.push('"');
    for character in text.chars() {
        match character {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            '\u{8}' => out.push_str("\\b"),
            '\u{c}' => out.push_str("\\f"),
            c if (c as u32) < 0x20 => {
                out.push_str(&format!("\\u{:04x}", c as u32));
            }
            c => out.push(c),
        }
    }
    out.push('"');
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trips_escaped_strings() {
        let original = "Pempek \"bulat\" \\ baris\nbaru\ttab \u{1} emoji 😀";
        let mut written = String::new();
        write_string(&mut written, original);
        assert!(parse("x").is_err());
        assert_eq!(parse(&written).unwrap().as_str(), Some(original));
    }

    #[test]
    fn keeps_integers_exact_and_rejects_junk() {
        let value = parse(r#"{"a":1797681600000,"b":-1.5,"c":[true,null]}"#).unwrap();
        assert_eq!(value.get("a").unwrap().as_i64(), Some(1_797_681_600_000));
        assert_eq!(value.get("b").unwrap().as_f64(), Some(-1.5));
        assert!(value.get("c").unwrap().as_array().is_some());
        assert!(parse(r#"{"a":1}"#).is_ok());
        assert!(parse(r#"{"a":1} x"#).is_err());
        assert!(parse(r#"{"a":1,"a":2}"#).is_err());
        assert!(parse(r#"{"a":01}"#).is_err());
    }
}
