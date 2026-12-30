//! Strict JSON (RFC 8259 with CLOUD_BACKUP.md section 5's rules): no key twice (compared after escapes), nesting at most 16,
//! nothing before or after the value, a whole number kept apart from `3.0` or `1e2`, strict UTF-8. A lone surrogate escape is
//! refused (a Rust `String` cannot hold one; the Swift reader refuses it too, the Kotlin and JS ones accept it; no writer makes one).

use crate::{Error, Result};
use std::collections::BTreeSet;

#[derive(Debug, Clone, PartialEq)]
pub enum Value {
    Null,
    Bool(bool),
    /// A whole number that fits an i64. `-0` reads as 0 (Android's reading; section 5 does not say).
    Int(i64),
    /// Any other number (a fraction, an exponent, or past i64), kept as written. One past a double's range (`1e400`) too: a
    /// field nobody reads may hold it (Android's org.json refuses it inside an object, the JVM's keeps it, as this does).
    Num(String),
    Str(String),
    Arr(Vec<Value>),
    /// The fields in the order written.
    Obj(Vec<(String, Value)>),
}

impl Value {
    pub fn get(&self, key: &str) -> Option<&Value> {
        match self {
            Value::Obj(f) => f.iter().find(|(k, _)| k == key).map(|(_, v)| v),
            _ => None,
        }
    }
}

const MAX_DEPTH: usize = 16;
const BAD: Error = Error::Damaged("not strict JSON");

/// One strict JSON value, from UTF-8 bytes read strictly (no replacement characters).
pub fn parse_bytes(bytes: &[u8]) -> Result<Value> {
    parse(std::str::from_utf8(bytes).map_err(|_| Error::Damaged("not UTF-8"))?)
}

pub fn parse(text: &str) -> Result<Value> {
    let mut p = P { s: text.as_bytes(), i: 0 };
    p.ws();
    let v = p.value(0)?;
    p.ws();
    if p.i == p.s.len() { Ok(v) } else { Err(BAD) }
}

/// `text` as a JSON string the way the app writes one: `"` and `\` escaped, control characters as `\u00xx`, everything else as it is.
pub fn write_string(out: &mut String, text: &str) {
    out.push('"');
    for c in text.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            c if u32::from(c) < 0x20 => {
                out.push_str("\\u00");
                out.push_str(&crate::to_hex(&[c as u8]));
            }
            c => out.push(c),
        }
    }
    out.push('"');
}

struct P<'a> {
    s: &'a [u8],
    i: usize,
}

impl P<'_> {
    fn peek(&self) -> Option<u8> {
        self.s.get(self.i).copied()
    }

    fn ws(&mut self) {
        while matches!(self.peek(), Some(b' ' | b'\t' | b'\n' | b'\r')) {
            self.i += 1;
        }
    }

    fn eat(&mut self, c: u8) -> Result<()> {
        if self.peek() == Some(c) {
            self.i += 1;
            Ok(())
        } else {
            Err(BAD)
        }
    }

    fn lit(&mut self, word: &[u8], v: Value) -> Result<Value> {
        if self.s.get(self.i..).is_some_and(|rest| rest.starts_with(word)) {
            self.i += word.len();
            Ok(v)
        } else {
            Err(BAD)
        }
    }

    fn value(&mut self, depth: usize) -> Result<Value> {
        match self.peek().ok_or(BAD)? {
            b'{' => self.object(depth + 1),
            b'[' => self.array(depth + 1),
            b'"' => self.string().map(Value::Str),
            b't' => self.lit(b"true", Value::Bool(true)),
            b'f' => self.lit(b"false", Value::Bool(false)),
            b'n' => self.lit(b"null", Value::Null),
            _ => self.number(),
        }
    }

    fn object(&mut self, depth: usize) -> Result<Value> {
        if depth > MAX_DEPTH {
            return Err(BAD);
        }
        self.i += 1;
        let (mut out, mut seen) = (Vec::new(), BTreeSet::new());
        self.ws();
        if self.eat(b'}').is_ok() {
            return Ok(Value::Obj(out));
        }
        loop {
            self.ws();
            let k = self.string()?;
            if !seen.insert(k.clone()) {
                return Err(BAD);
            }
            self.ws();
            self.eat(b':')?;
            self.ws();
            let v = self.value(depth)?;
            out.push((k, v));
            self.ws();
            if self.eat(b'}').is_ok() {
                return Ok(Value::Obj(out));
            }
            self.eat(b',')?;
        }
    }

    fn array(&mut self, depth: usize) -> Result<Value> {
        if depth > MAX_DEPTH {
            return Err(BAD);
        }
        self.i += 1;
        let mut out = Vec::new();
        self.ws();
        if self.eat(b']').is_ok() {
            return Ok(Value::Arr(out));
        }
        loop {
            self.ws();
            out.push(self.value(depth)?);
            self.ws();
            if self.eat(b']').is_ok() {
                return Ok(Value::Arr(out));
            }
            self.eat(b',')?;
        }
    }

    fn hex4(&mut self) -> Result<u32> {
        let h = self.s.get(self.i..self.i + 4).ok_or(BAD)?;
        let mut n = 0u32;
        for c in h {
            n = n << 4 | char::from(*c).to_digit(16).ok_or(BAD)?;
        }
        self.i += 4;
        Ok(n)
    }

    fn escape(&mut self) -> Result<char> {
        let e = self.peek().ok_or(BAD)?;
        self.i += 1;
        Ok(match e {
            b'"' => '"',
            b'\\' => '\\',
            b'/' => '/',
            b'b' => '\u{8}',
            b'f' => '\u{c}',
            b'n' => '\n',
            b'r' => '\r',
            b't' => '\t',
            b'u' => {
                let hi = self.hex4()?;
                let cp = if (0xD800..0xDC00).contains(&hi) {
                    self.eat(b'\\')?;
                    self.eat(b'u')?;
                    let lo = self.hex4()?;
                    if !(0xDC00..0xE000).contains(&lo) {
                        return Err(BAD);
                    }
                    0x10000 + ((hi - 0xD800) << 10) + (lo - 0xDC00)
                } else {
                    hi
                };
                char::from_u32(cp).ok_or(BAD)?
            }
            _ => return Err(BAD),
        })
    }

    fn string(&mut self) -> Result<String> {
        self.eat(b'"')?;
        let mut out = String::new();
        loop {
            let start = self.i;
            while self.peek().is_some_and(|c| c != b'"' && c != b'\\' && c >= 0x20) {
                self.i += 1;
            }
            // The run stops only at ASCII bytes of a &str, so it is whole UTF-8.
            out.push_str(self.s.get(start..self.i).and_then(|r| std::str::from_utf8(r).ok()).ok_or(BAD)?);
            match self.peek().ok_or(BAD)? {
                b'"' => {
                    self.i += 1;
                    return Ok(out);
                }
                b'\\' => {
                    self.i += 1;
                    out.push(self.escape()?);
                }
                _ => return Err(BAD),
            }
        }
    }

    fn digits(&mut self) -> usize {
        let s = self.i;
        while self.peek().is_some_and(|c| c.is_ascii_digit()) {
            self.i += 1;
        }
        self.i - s
    }

    fn number(&mut self) -> Result<Value> {
        let start = self.i;
        let _ = self.eat(b'-');
        match self.peek() {
            Some(b'0') => self.i += 1,
            Some(b'1'..=b'9') => {
                self.digits();
            }
            _ => return Err(BAD),
        }
        let mut whole = true;
        if self.eat(b'.').is_ok() {
            whole = false;
            if self.digits() == 0 {
                return Err(BAD);
            }
        }
        if matches!(self.peek(), Some(b'e' | b'E')) {
            whole = false;
            self.i += 1;
            if matches!(self.peek(), Some(b'+' | b'-')) {
                self.i += 1;
            }
            if self.digits() == 0 {
                return Err(BAD);
            }
        }
        let text = self.s.get(start..self.i).and_then(|r| std::str::from_utf8(r).ok()).ok_or(BAD)?;
        Ok(match (whole, text.parse::<i64>()) {
            (true, Ok(n)) => Value::Int(n),
            _ => Value::Num(text.to_string()),
        })
    }
}
