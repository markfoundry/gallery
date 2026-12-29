//! A bucket as a directory, so the interop check can hand one to the Kotlin tests and take one back: each object is the
//! file at its key (a `/` in a key is a folder). A key with an empty, `.` or `..` part, a backslash or a NUL is refused.

use gcb_engine::testkit::MemBucket;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

fn path_of(root: &Path, key: &str) -> io::Result<PathBuf> {
    let bad = key.is_empty() || key.contains('\\') || key.contains('\0') || key.split('/').any(|p| p.is_empty() || p == "." || p == "..");
    if bad {
        return Err(io::Error::new(io::ErrorKind::InvalidInput, "a key that is not a path"));
    }
    Ok(key.split('/').fold(root.to_path_buf(), |p, part| p.join(part)))
}

/// Every file under `root` as an object of `bucket`, its key the path relative to `root` with `/` between parts.
pub fn load(bucket: &MemBucket, root: &Path) -> io::Result<usize> {
    let mut objects = Vec::new();
    let mut dirs = vec![(root.to_path_buf(), String::new())];
    while let Some((dir, prefix)) = dirs.pop() {
        for entry in fs::read_dir(&dir)? {
            let entry = entry?;
            let name = entry.file_name().into_string().map_err(|_| io::Error::new(io::ErrorKind::InvalidData, "a name that is not UTF-8"))?;
            let key = format!("{prefix}{name}");
            if entry.file_type()?.is_dir() {
                dirs.push((entry.path(), format!("{key}/")));
            } else {
                objects.push((key, fs::read(entry.path())?));
            }
        }
    }
    let n = objects.len();
    bucket.load(objects);
    Ok(n)
}

/// Writes every live object of `bucket` under `root` (which must not exist yet or be empty).
pub fn dump(bucket: &MemBucket, root: &Path) -> io::Result<usize> {
    let objects = bucket.dump();
    for (key, bytes) in &objects {
        let path = path_of(root, key)?;
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent)?;
        }
        fs::write(path, bytes)?;
    }
    Ok(objects.len())
}
