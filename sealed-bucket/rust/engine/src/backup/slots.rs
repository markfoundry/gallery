//! Kotlin `UploadSlots`: which waiting file may start uploading now (docs/CLOUD_BACKUP.md 13.11). Pure, as in Kotlin: the
//! run's own thread (`keyed_uploads`) adds every file in the plan's order, asks `take` whenever a slot may be free and says when
//! a file `ended`; the upload threads never touch it, so it needs no lock.
//!
//! - At most `slots` files at once, or fewer when `take_within` is given a limit (the host narrows the uploads while the phone
//!   asks for it: a limit under one is one, and one over `slots` changes nothing). The lane rule below counts the narrowed slots.
//! - A file under `small_below` is small. With two slots or more and a small file waiting, big files hold at most `slots - 1`:
//!   the last slot is the small files' lane. Each kind keeps the plan's order, and of the two the earlier goes first.
//! - What the files in flight hold in memory stays within `memory_budget`: a file that does not fit waits, except that a file
//!   always starts when nothing runs, and a small one when no other small one runs.

use std::collections::{HashMap, VecDeque};

/// Files a run uploads at once unless the destination says otherwise (Kotlin `BucketBackupTarget.DEFAULT_UPLOADS`).
pub const DEFAULT_UPLOADS: u32 = 3;
/// Never more uploads at once than this, whatever is asked.
pub const MAX: u32 = 4;
/// Every photo a phone camera writes and clips of a few seconds.
pub const SMALL_BELOW: u64 = 32 * 1024 * 1024;

#[derive(Debug, Clone, Copy)]
struct Waiting {
    index: usize,
    small: bool,
    memory: u64,
}

#[derive(Debug)]
pub struct UploadSlots {
    slots: usize,
    memory_budget: u64,
    small_below: u64,
    small: VecDeque<Waiting>,
    big: VecDeque<Waiting>,
    running: HashMap<usize, Waiting>,
    held: u64,
    small_running: usize,
}

impl UploadSlots {
    pub fn new(slots: u32, memory_budget: u64) -> UploadSlots {
        UploadSlots::with_small_below(slots, memory_budget, SMALL_BELOW)
    }

    pub fn with_small_below(slots: u32, memory_budget: u64, small_below: u64) -> UploadSlots {
        UploadSlots {
            slots: slots as usize,
            memory_budget,
            small_below,
            small: VecDeque::new(),
            big: VecDeque::new(),
            running: HashMap::new(),
            held: 0,
            small_running: 0,
        }
    }

    fn waiting(&self, index: usize, size: u64, memory: u64) -> Waiting {
        Waiting { index, small: size < self.small_below, memory }
    }

    /// Adds the file at plan position `index`, of `size` bytes, that holds `memory` while it uploads. In the plan's order.
    pub fn add(&mut self, index: usize, size: u64, memory: u64) {
        let w = self.waiting(index, size, memory);
        if w.small { self.small.push_back(w) } else { self.big.push_back(w) }
    }

    /// The file waits again in the plan's order among its kind: it gave its slot back to wait for an identical file in flight.
    pub fn put_back(&mut self, index: usize, size: u64, memory: u64) {
        let w = self.waiting(index, size, memory);
        let lane = if w.small { &mut self.small } else { &mut self.big };
        match lane.iter().position(|x| x.index > index) {
            Some(at) => lane.insert(at, w),
            None => lane.push_back(w),
        }
    }

    /// True while a file waits to start (not counting the ones in flight).
    pub fn has_waiting(&self) -> bool {
        !self.small.is_empty() || !self.big.is_empty()
    }

    /// `take_within` with no limit of the host's: every slot, and big files in any of them.
    pub fn take(&mut self) -> Option<usize> {
        self.take_within(i32::MAX, i32::MAX)
    }

    /// The plan position of the file to start now (counted as running from now), or `None` when none may start. `limit`: at
    /// most this many at once, now. `big_limit`: of those, at most this many big files; the small files' lanes are not counted
    /// by it. **Under one: big files go alone**, one at a time and only when nothing else is in flight and no small file
    /// waits, so every small file goes first and a big one then has the line to itself.
    pub fn take_within(&mut self, limit: i32, big_limit: i32) -> Option<usize> {
        let open = usize::try_from(limit).unwrap_or(0).clamp(1, self.slots.max(1));
        if self.running.len() >= open {
            return None;
        }
        let s = self.small.front().copied();
        let b = self.big.front().copied();
        let order: Vec<Waiting> = match (s, b) {
            (Some(s), Some(b)) if b.index < s.index => vec![b, s],
            _ => s.into_iter().chain(b).collect(),
        };
        let w = order.into_iter().find(|w| self.fits(w, open, big_limit))?;
        if w.small { self.small.pop_front() } else { self.big.pop_front() };
        self.running.insert(w.index, w);
        self.held += w.memory;
        if w.small {
            self.small_running += 1;
        }
        Some(w.index)
    }

    fn fits(&self, w: &Waiting, open: usize, big_limit: i32) -> bool {
        if !w.small && big_limit < 1 {
            return self.running.is_empty() && self.small.is_empty();
        }
        if self.running.is_empty() {
            return true;
        }
        let within = self.held.saturating_add(w.memory) <= self.memory_budget;
        if w.small {
            return within || self.small_running == 0;
        }
        let lane = if open >= 2 && !self.small.is_empty() { open - 1 } else { open };
        let big_slots = lane.min(usize::try_from(big_limit).unwrap_or(0));
        self.running.len() - self.small_running < big_slots && within
    }

    /// The file at plan position `index` is done with its slot (copied, failed or stopped).
    pub fn ended(&mut self, index: usize) {
        let Some(w) = self.running.remove(&index) else { return };
        self.held -= w.memory;
        if w.small {
            self.small_running -= 1;
        }
    }

    pub fn running(&self) -> usize {
        self.running.len()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashSet;

    const MIB: u64 = 1024 * 1024;
    const PART: u64 = 8 * MIB;
    const PHOTO: u64 = 5 * MIB;
    const VIDEO: u64 = 900 * MIB;

    fn slots(n: u32, sizes: &[u64]) -> UploadSlots {
        let mut s = UploadSlots::new(n, u64::from(n) * PART);
        for (i, size) in sizes.iter().enumerate() {
            s.add(i, *size, PART);
        }
        s
    }

    fn take_all(s: &mut UploadSlots) -> Vec<usize> {
        std::iter::from_fn(|| s.take()).collect()
    }

    #[test]
    fn one_slot_takes_the_files_one_at_a_time_in_the_plans_order_whatever_their_size() {
        let mut s = slots(1, &[VIDEO, PHOTO, VIDEO, PHOTO]);
        for i in 0..4 {
            assert_eq!(take_all(&mut s), vec![i]);
            s.ended(i);
        }
        assert_eq!(s.take(), None);
    }

    #[test]
    fn big_files_leave_the_last_slot_to_the_small_ones_while_one_waits() {
        let mut s = slots(3, &[VIDEO, VIDEO, VIDEO, PHOTO, PHOTO]);
        assert_eq!(take_all(&mut s), vec![0, 1, 3], "two videos and a photo, never three videos");
        s.ended(3);
        assert_eq!(take_all(&mut s), vec![4]);
        s.ended(4);
        assert_eq!(take_all(&mut s), vec![2], "no photo is left: the third video takes the lane");
    }

    #[test]
    fn when_no_small_file_is_left_big_files_take_every_slot() {
        let mut s = slots(4, &[VIDEO; 5]);
        assert_eq!(take_all(&mut s), vec![0, 1, 2, 3]);
        s.ended(2);
        assert_eq!(take_all(&mut s), vec![4]);
    }

    #[test]
    fn each_kind_keeps_the_plans_order_and_the_earlier_of_the_two_goes_first() {
        let mut s = slots(2, &[PHOTO, VIDEO, PHOTO, VIDEO, PHOTO]);
        assert_eq!(take_all(&mut s), vec![0, 1]);
        s.ended(0);
        assert_eq!(take_all(&mut s), vec![2]);
        s.ended(1);
        assert_eq!(take_all(&mut s), vec![3]);
        s.ended(2);
        assert_eq!(take_all(&mut s), vec![4]);
    }

    #[test]
    fn a_file_just_under_the_line_is_small_and_one_at_it_is_big() {
        let mut s = slots(2, &[SMALL_BELOW, SMALL_BELOW, SMALL_BELOW - 1]);
        assert_eq!(take_all(&mut s), vec![0, 2]);
    }

    #[test]
    fn a_file_whose_part_passes_the_budget_runs_alone_or_beside_one_small_file() {
        let mut s = UploadSlots::new(3, 3 * PART);
        s.add(0, 600_000 * MIB, 64 * MIB);
        s.add(1, VIDEO, PART);
        s.add(2, PHOTO, PART);
        s.add(3, PHOTO, PART);
        assert_eq!(take_all(&mut s), vec![0, 2]);
        s.ended(2);
        assert_eq!(take_all(&mut s), vec![3]);
        s.ended(0);
        assert_eq!(take_all(&mut s), vec![1]);
    }

    #[test]
    fn a_giant_waits_until_nothing_else_runs() {
        let mut s = UploadSlots::new(3, 3 * PART);
        s.add(0, VIDEO, PART);
        s.add(1, 600_000 * MIB, 64 * MIB);
        s.add(2, VIDEO, PART);
        assert_eq!(take_all(&mut s), vec![0]);
        s.ended(0);
        assert_eq!(take_all(&mut s), vec![1]);
        s.ended(1);
        assert_eq!(take_all(&mut s), vec![2]);
    }

    #[test]
    fn a_file_that_holds_no_memory_still_waits_for_a_slot() {
        let mut s = UploadSlots::new(2, 2 * PART);
        s.add(0, VIDEO, PART);
        s.add(1, VIDEO, 0);
        s.add(2, VIDEO, 0);
        assert_eq!(take_all(&mut s), vec![0, 1]);
    }

    fn take_all_within(s: &mut UploadSlots, limit: i32, big_limit: i32) -> Vec<usize> {
        std::iter::from_fn(|| s.take_within(limit, big_limit)).collect()
    }

    #[test]
    fn a_limit_narrows_the_slots_only_for_the_ask_and_never_below_one() {
        let mut s = slots(3, &[PHOTO, PHOTO, PHOTO, PHOTO]);
        assert_eq!(take_all_within(&mut s, 1, i32::MAX), vec![0]);
        assert_eq!(s.take_within(1, i32::MAX), None, "two in flight is over a limit of one");
        assert_eq!(take_all_within(&mut s, 2, i32::MAX), vec![1]);
        assert_eq!(take_all_within(&mut s, 99, i32::MAX), vec![2], "the files' own slots are the most, whatever is asked");
        s.ended(0);
        s.ended(1);
        s.ended(2);
        assert_eq!(take_all_within(&mut s, 0, i32::MAX), vec![3], "none or less is one");
        let mut n = slots(3, &[PHOTO, PHOTO]);
        assert_eq!(take_all_within(&mut n, -4, i32::MAX), vec![0], "a negative limit is one too");
    }

    #[test]
    fn the_lane_for_small_files_follows_the_narrowed_count() {
        let mut s = slots(3, &[VIDEO, VIDEO, PHOTO]);
        assert_eq!(take_all_within(&mut s, 2, i32::MAX), vec![0, 2], "two slots: one video and the photo's lane, not two videos");
        s.ended(0);
        s.ended(2);
        assert_eq!(take_all_within(&mut s, 1, i32::MAX), vec![1], "one slot: the next file, whatever its size");
    }

    #[test]
    fn a_limit_on_big_files_holds_them_to_that_many_whatever_is_free_and_small_ones_are_not_counted() {
        let mut s = slots(4, &[VIDEO, VIDEO, PHOTO, PHOTO, PHOTO, VIDEO]);
        assert_eq!(take_all_within(&mut s, 4, 1), vec![0, 2, 3, 4], "one video, and the photos fill the rest");
        s.ended(2);
        s.ended(3);
        s.ended(4);
        assert_eq!(s.take_within(4, 1), None, "three slots are free and no photo waits: still no second video");
        s.ended(0);
        assert_eq!(take_all_within(&mut s, 4, 1), vec![1]);
        assert_eq!(s.take_within(4, i32::MAX), Some(5), "without the limit the next one starts beside it");
    }

    #[test]
    fn under_one_big_files_go_alone_after_every_small_file() {
        // Videos first in the plan, and still every photo goes before them.
        let mut s = slots(4, &[VIDEO, VIDEO, PHOTO, PHOTO, PHOTO, PHOTO, PHOTO]);
        assert_eq!(take_all_within(&mut s, 4, 0), vec![2, 3, 4, 5], "the photos, four at once");
        s.ended(2);
        assert_eq!(take_all_within(&mut s, 4, 0), vec![6], "the last photo, and no video beside photos");
        s.ended(3);
        s.ended(4);
        s.ended(5);
        assert_eq!(s.take_within(4, 0), None, "one photo is still in flight: the video waits for the line");
        s.ended(6);
        assert_eq!(take_all_within(&mut s, 4, 0), vec![0], "then one video, alone");
        s.ended(0);
        assert_eq!(take_all_within(&mut s, 4, 0), vec![1]);
        s.ended(1);
        assert_eq!(s.take_within(4, 0), None);
        // A photo that waits again (it gave its slot back) goes beside a video that is in flight, as ever: nothing ever stalls.
        let mut t = slots(4, &[VIDEO, PHOTO]);
        assert_eq!(take_all_within(&mut t, 4, 0), vec![1]);
        t.ended(1);
        assert_eq!(take_all_within(&mut t, 4, 0), vec![0]);
        t.put_back(1, 1, 1);
        assert_eq!(t.take_within(4, 0), Some(1));
        // Only videos: one at a time.
        let mut v = slots(2, &[VIDEO, VIDEO]);
        assert_eq!(take_all_within(&mut v, 2, 0), vec![0]);
        assert!(v.has_waiting());
    }

    #[test]
    fn an_end_that_is_not_running_changes_nothing() {
        let mut s = slots(1, &[PHOTO, PHOTO]);
        assert_eq!(take_all(&mut s), vec![0]);
        s.ended(1);
        assert_eq!(s.take(), None);
    }

    #[test]
    fn a_file_put_back_waits_in_its_place_in_the_plan() {
        let mut s = slots(1, &[PHOTO, PHOTO, PHOTO]);
        assert_eq!(take_all(&mut s), vec![0]);
        s.ended(0);
        assert_eq!(take_all(&mut s), vec![1]);
        s.ended(1);
        s.put_back(0, PHOTO, PART);
        assert_eq!(take_all(&mut s), vec![0], "before 2, as in the plan");
    }

    /// A small linear congruential generator: the property test's own randomness, the same on every run.
    struct Lcg(u64);

    impl Lcg {
        fn next(&mut self, n: u64) -> u64 {
            self.0 = self.0.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(1_442_695_040_888_963_407);
            (self.0 >> 33) % n
        }
    }

    #[test]
    fn at_random_the_slots_the_lane_and_the_budget_hold_and_every_file_starts() {
        for seed in 1..=200u64 {
            let mut rnd = Lcg(seed);
            let n = 1 + rnd.next(u64::from(MAX)) as u32;
            let budget = u64::from(n) * PART;
            let count = 1 + rnd.next(40) as usize;
            let sizes: Vec<u64> = (0..count)
                .map(|_| match rnd.next(10) {
                    0 => 80_000 * MIB,
                    1..=3 => (32 + rnd.next(4000)) * MIB,
                    _ => rnd.next(32 * 1024) * 1024,
                })
                .collect();
            let memory: Vec<u64> = sizes.iter().map(|s| if *s > 70_000 * MIB { 9 * MIB + rnd.next(56) * MIB } else { PART }).collect();
            let mut s = UploadSlots::new(n, budget);
            for i in 0..count {
                s.add(i, sizes[i], memory[i]);
            }
            let (mut running, mut started, mut steps) = (Vec::<usize>::new(), HashSet::new(), 0);
            while started.len() < count || !running.is_empty() {
                steps += 1;
                assert!(steps < 10_000, "seed {seed} never ends");
                for i in take_all(&mut s) {
                    assert!(started.insert(i), "seed {seed} started {i} twice");
                    running.push(i);
                }
                let small = |i: usize| sizes[i] < SMALL_BELOW;
                assert!(running.len() <= n as usize, "seed {seed}");
                let small_waiting = (0..count).any(|i| !started.contains(&i) && small(i));
                if n >= 2 && small_waiting {
                    assert!(running.iter().filter(|i| !small(**i)).count() <= n as usize - 1, "seed {seed}: big files took the lane");
                }
                let held: u64 = running.iter().map(|i| memory[*i]).sum();
                if let Some(most) = running.iter().map(|i| memory[*i]).max() {
                    assert!(held <= budget.max(most) + PART, "seed {seed}: {held} held");
                }
                if memory.iter().all(|m| *m == PART) {
                    assert!(held <= budget, "seed {seed}: {held} held with parts of 8 MiB only");
                }
                assert!(!running.is_empty() || started.len() == count, "seed {seed}: nothing runs and nothing starts");
                if !running.is_empty() {
                    let done = running.remove(rnd.next(running.len() as u64) as usize);
                    s.ended(done);
                }
            }
        }
    }
}
