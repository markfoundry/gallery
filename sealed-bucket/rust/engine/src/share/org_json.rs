//! JSON written the way Android's `org.json` writes it (`JSONObject.toString()` through `JSONStringer`), so a file the Rust
//! engine saves is the file the Kotlin app saved: keys in the order put, no spaces, `"` `\` and `/` escaped with a backslash,
//! `\t \b \n \r \f`, any other character below 0x20 as `\u00xx`, everything else as it is. The phone's state files (the share
//! list, the share site, the restore queue) are written with it; they are read with `gcb_core::json`, which takes any order and
//! either spelling of `/`.

use gcb_core::json::Value;
use zeroize::Zeroize;

/// One JSON object, built in the order its keys are put.
#[derive(Default)]
pub struct Obj {
    out: String,
}

impl Obj {
    pub fn new() -> Obj {
        Obj::default()
    }

    /// An object of at most `bytes` written: the buffer never grows, so no copy of a secret it holds is left behind.
    pub fn with_capacity(bytes: usize) -> Obj {
        Obj { out: String::with_capacity(bytes) }
    }

    fn key(&mut self, key: &str) -> &mut String {
        self.out.push(if self.out.is_empty() { '{' } else { ',' });
        string(&mut self.out, key);
        self.out.push(':');
        &mut self.out
    }

    pub fn str(mut self, key: &str, value: &str) -> Obj {
        let out = self.key(key);
        string(out, value);
        self
    }

    pub fn int(mut self, key: &str, value: i64) -> Obj {
        self.key(key).push_str(&value.to_string());
        self
    }

    pub fn bool(mut self, key: &str, value: bool) -> Obj {
        self.key(key).push_str(if value { "true" } else { "false" });
        self
    }

    /// `value`, already JSON (an array or an object of this writer).
    pub fn raw(mut self, key: &str, value: &str) -> Obj {
        self.key(key).push_str(value);
        self
    }

    pub fn end(mut self) -> String {
        if self.out.is_empty() {
            self.out.push('{');
        }
        self.out.push('}');
        self.out
    }
}

/// `[a,b,...]` of JSON values already written, in a buffer of exactly its length (it never grows, so leaves no copy).
pub fn array<S: AsRef<str>>(values: &[S]) -> String {
    let mut out = String::with_capacity(2 + values.iter().map(|v| v.as_ref().len() + 1).sum::<usize>());
    out.push('[');
    for (n, v) in values.iter().enumerate() {
        if n > 0 {
            out.push(',');
        }
        out.push_str(v.as_ref());
    }
    out.push(']');
    out
}

/// A state file as read, whose strings (keys too) are wiped when it goes: a link's key or the site's claim may be among
/// them. What `gcb_core::json` copies while it parses is not reached (as Kotlin's `String`s are not).
pub struct Wiped(pub Value);

impl std::ops::Deref for Wiped {
    type Target = Value;

    fn deref(&self) -> &Value {
        &self.0
    }
}

impl Drop for Wiped {
    fn drop(&mut self) {
        wipe(&mut self.0);
    }
}

fn wipe(v: &mut Value) {
    match v {
        Value::Str(s) | Value::Num(s) => s.zeroize(),
        Value::Arr(a) => a.iter_mut().for_each(wipe),
        Value::Obj(f) => f.iter_mut().for_each(|(k, v)| {
            k.zeroize();
            wipe(v);
        }),
        Value::Null | Value::Bool(_) | Value::Int(_) => {}
    }
}

/// `text` as `JSONStringer` quotes it.
pub fn string(out: &mut String, text: &str) {
    out.push('"');
    for c in text.chars() {
        match c {
            '"' | '\\' | '/' => {
                out.push('\\');
                out.push(c);
            }
            '\t' => out.push_str("\\t"),
            '\u{8}' => out.push_str("\\b"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\u{c}' => out.push_str("\\f"),
            c if u32::from(c) < 0x20 => out.push_str(&format!("\\u{:04x}", u32::from(c))),
            c => out.push(c),
        }
    }
    out.push('"');
}

/// `text` quoted, as a value for `array` or `raw`.
pub fn quoted(text: &str) -> String {
    let mut out = String::new();
    string(&mut out, text);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keys_keep_their_order_and_strings_are_escaped_as_android_does() {
        let o = Obj::new().int("v", 1).str("link", "https://v.example/#2.a\"b\\c").bool("x", false).raw("a", &array(&[quoted("p/q"), "7".to_owned()])).end();
        assert_eq!(o, r#"{"v":1,"link":"https:\/\/v.example\/#2.a\"b\\c","x":false,"a":["p\/q",7]}"#);
        let mut s = String::new();
        string(&mut s, "\t\u{8}\n\r\u{c}\u{1}\u{1f} é");
        assert_eq!(s, "\"\\t\\b\\n\\r\\f\\u0001\\u001f é\"");
        assert_eq!(Obj::new().end(), "{}");
        let back = gcb_core::json::parse(&o).unwrap();
        assert_eq!(back.get("link"), Some(&gcb_core::json::Value::Str("https://v.example/#2.a\"b\\c".to_owned())));
    }

    #[test]
    fn a_read_state_file_has_every_string_wiped_when_it_goes() {
        let mut v = gcb_core::json::parse(r#"{"s":"q1w2e3","n":1.5,"a":[{"k":"z9"}],"b":true}"#).unwrap();
        wipe(&mut v);
        assert_eq!(v, Value::Obj(vec![
            (String::new(), Value::Str(String::new())),
            (String::new(), Value::Num(String::new())),
            (String::new(), Value::Arr(vec![Value::Obj(vec![(String::new(), Value::Str(String::new()))])])),
            (String::new(), Value::Bool(true)),
        ]));
        assert_eq!(array::<&str>(&[]), "[]");
        let a = array(&["1", "2"]);
        assert_eq!(a, "[1,2]");
        assert!(a.capacity() <= 6, "sized once, never grown");
    }
}
