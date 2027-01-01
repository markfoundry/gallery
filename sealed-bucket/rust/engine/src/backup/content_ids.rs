//! Kotlin `ContentIds` and `ContentSource`: what the bucket's index says each content is stored as (docs/DEDUP.md section 3),
//! the SHA-256 of a file's bytes to the objects that hold them, read once a run before the first upload. Sorted by hash, then
//! id, and read-only once built, so the uploads of a run share it. An entry without a hash is never added, so it never matches.

/// (sha256, id, size), each hash and id 32 raw bytes, sorted.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct ContentIds {
    rows: Vec<([u8; 32], [u8; 32], u64)>,
}

impl ContentIds {
    pub fn len(&self) -> usize {
        self.rows.len()
    }

    pub fn is_empty(&self) -> bool {
        self.rows.is_empty()
    }

    /// The objects whose content hashes to `sha256` (64 lower-case hex) as (id, size), the smallest id first.
    pub fn holders(&self, sha256: &str) -> Vec<(String, u64)> {
        let Ok(want) = gcb_core::hex_array::<32>(sha256) else { return Vec::new() };
        let from = self.rows.partition_point(|r| r.0 < want);
        self.rows[from..].iter().take_while(|r| r.0 == want).map(|r| (gcb_core::to_hex(&r.1), r.2)).collect()
    }
}

/// Collects entries in any order; `build` sorts them. A hash or id that is not 64 lower-case hex is left out.
#[derive(Debug, Default)]
pub struct Builder {
    rows: Vec<([u8; 32], [u8; 32], u64)>,
}

impl Builder {
    pub fn add(&mut self, sha256: &str, id: &str, size: u64) {
        if let (Ok(s), Ok(i)) = (gcb_core::hex_array::<32>(sha256), gcb_core::hex_array::<32>(id)) {
            self.rows.push((s, i, size));
        }
    }

    pub fn build(mut self) -> ContentIds {
        self.rows.sort_by(|a, b| a.0.cmp(&b.0).then(a.1.cmp(&b.1)));
        ContentIds { rows: self.rows }
    }
}

/// Where a run learns what the bucket holds by content: `None` when it cannot be read now, and the run uploads as before.
pub trait ContentSource: Send + Sync {
    fn read(&self) -> Option<ContentIds>;
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sha(text: &str) -> String {
        gcb_core::hash::sha256_hex(text.as_bytes())
    }

    #[test]
    fn each_hash_finds_its_objects_smallest_id_first_and_nothing_else() {
        let mut b = Builder::default();
        for i in (1..=600u64).rev() {
            b.add(&sha(&format!("file {i}")), &sha(&format!("id {i}")), i);
        }
        let mut twin = vec![sha("id twin b"), sha("id twin a")];
        twin.sort();
        b.add(&sha("file 7"), &twin[1], 7);
        b.add(&sha("file 7"), &twin[0], 7);
        let map = b.build();
        assert_eq!(map.len(), 602);
        for i in [1u64, 2, 300, 599, 600] {
            assert_eq!(map.holders(&sha(&format!("file {i}"))), vec![(sha(&format!("id {i}")), i)]);
        }
        let mut all = twin.clone();
        all.push(sha("id 7"));
        all.sort();
        assert_eq!(map.holders(&sha("file 7")), all.into_iter().map(|h| (h, 7)).collect::<Vec<_>>());
        assert!(map.holders(&sha("not there")).is_empty());
    }

    #[test]
    fn a_hash_or_an_id_that_is_not_lower_case_hex_of_32_bytes_is_left_out_and_never_matches() {
        let mut b = Builder::default();
        b.add(&sha("a").to_uppercase(), &sha("id a"), 1);
        b.add(&sha("b"), &sha("id b")[..62], 1);
        b.add("", &sha("id c"), 1);
        b.add(&sha("d"), &sha("id d"), 1);
        let map = b.build();
        assert_eq!(map.len(), 1);
        assert!(map.holders(&sha("a")).is_empty() && map.holders(&sha("a").to_uppercase()).is_empty());
        assert!(map.holders(&sha("b")).is_empty());
        assert!(map.holders("").is_empty());
        assert_eq!(map.holders(&sha("d")).len(), 1);
    }

    #[test]
    fn an_empty_map_answers_nothing() {
        assert!(Builder::default().build().holders(&sha("x")).is_empty());
    }
}
