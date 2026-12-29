//! JSON written the way Android's `org.json` writes it (`JSONObject.toString()` through `JSONStringer`), so a file the Rust
//! engine saves is the file the Kotlin app saved: keys in the order put, no spaces, `"` `\` and `/` escaped with a backslash,
//! `\t \b \n \r \f`, any other character below 0x20 as `\u00xx`, everything else as it is. The phone's state files (the share
//! list, the share site, the restore queue) are written with it; they are read with `gcb_core::json`, which takes any order and
//! either spelling of `/`.

/// One JSON object, built in the order its keys are put.
#[derive(Default)]
pub struct Obj {
    out: String,
}

impl Obj {
    pub fn new() -> Obj {
        Obj::default()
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

/// `[a,b,...]` of JSON values already written.
pub fn array<I: IntoIterator<Item = String>>(values: I) -> String {
    let mut out = String::from("[");
    for (n, v) in values.into_iter().enumerate() {
        if n > 0 {
            out.push(',');
        }
        out.push_str(&v);
    }
    out.push(']');
    out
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
        let o = Obj::new().int("v", 1).str("link", "https://v.example/#2.a\"b\\c").bool("x", false).raw("a", &array([quoted("p/q"), "7".to_owned()])).end();
        assert_eq!(o, r#"{"v":1,"link":"https:\/\/v.example\/#2.a\"b\\c","x":false,"a":["p\/q",7]}"#);
        let mut s = String::new();
        string(&mut s, "\t\u{8}\n\r\u{c}\u{1}\u{1f} é");
        assert_eq!(s, "\"\\t\\b\\n\\r\\f\\u0001\\u001f é\"");
        assert_eq!(Obj::new().end(), "{}");
        let back = gcb_core::json::parse(&o).unwrap();
        assert_eq!(back.get("link"), Some(&gcb_core::json::Value::Str("https://v.example/#2.a\"b\\c".to_owned())));
    }
}
