//! `cargo run -p gcb-bindgen -- generate --library <libgcb_ffi> --language kotlin|swift --out-dir <dir>`
fn main() {
    uniffi::uniffi_bindgen_main()
}
