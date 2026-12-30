//! Rules about the crate's own sources that a compiler does not check: no call that panics on purpose, no unsafe opt-out.

#[test]
fn the_sources_never_panic_on_purpose() {
    let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("src");
    let mut seen = 0;
    for entry in std::fs::read_dir(&dir).unwrap() {
        let path = entry.unwrap().path();
        let text = std::fs::read_to_string(&path).unwrap();
        for (n, line) in text.lines().enumerate() {
            let code = line.split("//").next().unwrap();
            for bad in [".unwrap()", ".expect(", "panic!", "unreachable!", "todo!", "unimplemented!", "allow(unsafe", "#[allow(clippy"] {
                assert!(!code.contains(bad), "{}:{}: {bad}", path.display(), n + 1);
            }
        }
        seen += 1;
    }
    assert!(seen >= 10, "read {seen} files");
}
