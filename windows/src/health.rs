//! How well a live stream plays, and which version of the channel to go on
//! with when it plays badly. The Android app has the same rules in
//! StreamHealth.kt and VersionHopper.kt.

use std::collections::{HashMap, VecDeque};
use std::time::{Duration, Instant};

const WINDOW: Duration = Duration::from_secs(60);
/// Live streams run dry for a moment all the time; this long is a stop.
const STOP: Duration = Duration::from_secs(1);
/// The picture is frozen when it moved fewer than `MOVING` times in this long.
/// Not zero, because MDK still shows one frame a second while a stream is dry.
const FROZEN: Duration = Duration::from_millis(1500);
const MOVING: u64 = 5;
/// How long to stay on the least bad version once each had its go.
const REST: Duration = Duration::from_secs(10 * 60);

/// Pictures shown and lost since the engine started.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Frames {
    pub shown: u64,
    pub lost: u64,
}

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub enum Level {
    #[default]
    Stable,
    Unstable,
    Stopped,
}

/// How a live stream did over the last minute.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Report {
    pub level: Level,
    pub stops: usize,
    pub stopped: Duration,
    /// Part of the pictures that never showed, 0..1.
    pub lost: f32,
    /// Bad enough to look for another version.
    pub poor: bool,
    /// Compares versions: 0 is flawless, and higher is worse.
    pub trouble: f32,
}

struct Slice {
    end: Instant,
    length: Duration,
    stopped: bool,
    /// None when the player counted none.
    frames: Option<Frames>,
}

struct Look {
    at: Instant,
    playing: bool,
    frames: Option<Frames>,
}

/// Watches a live stream for stops, a frozen picture and lost frames. Give
/// it a look at the player a few times a second.
#[derive(Default)]
pub struct StreamHealth {
    slices: VecDeque<Slice>,
    last: Option<Look>,
    /// The picture moved at a normal pace before. Some radio stations send a
    /// still picture once a second, and that isn't a stop.
    moves: bool,
}

impl StreamHealth {
    /// `frames` is None while there is no picture, as for radio stations.
    pub fn observe(&mut self, now: Instant, playing: bool, frames: Option<Frames>) -> Report {
        if let Some(before) = self.last.replace(Look { at: now, playing, frames }) {
            self.slices.push_back(Slice {
                end: now,
                length: now - before.at,
                stopped: !before.playing,
                frames: grown(before.frames, frames),
            });
            while self.slices.front().is_some_and(|s| now - s.end >= WINDOW) {
                self.slices.pop_front();
            }
        }
        let frozen = self.mark_frozen(now);
        self.report(!playing || frozen)
    }

    /// Whether the picture is frozen. If so, it was so for all of `FROZEN`.
    fn mark_frozen(&mut self, now: Instant) -> bool {
        let start = self.slices.partition_point(|s| now - s.end >= FROZEN);
        let recent = self.slices.range(start..);
        let long_enough = recent.clone().map(|s| s.length).sum::<Duration>() >= FROZEN;
        let Some(shown) = recent.map(|s| s.frames.map(|f| f.shown)).sum::<Option<u64>>() else { return false };
        self.moves |= shown >= MOVING;
        let frozen = self.moves && long_enough && shown < MOVING;
        if frozen {
            self.slices.range_mut(start..).for_each(|s| s.stopped = true);
        }
        frozen
    }

    /// Playback was paused: the time until the next look doesn't count.
    pub fn pause(&mut self) {
        self.last = None;
    }

    fn report(&self, stopped_now: bool) -> Report {
        let mut stops = Vec::new();
        let mut running = Duration::ZERO;
        for s in &self.slices {
            if s.stopped {
                running += s.length;
            } else {
                stops.push(std::mem::take(&mut running));
            }
        }
        stops.push(running);
        stops.retain(|&s| s >= STOP);
        let current = if stopped_now { running } else { Duration::ZERO };
        let stopped: Duration = stops.iter().sum();
        let watched: Duration = self.slices.iter().map(|s| s.length).sum();
        let shown: u64 = self.slices.iter().filter_map(|s| s.frames).map(|f| f.shown).sum();
        let missed: u64 = self.slices.iter().filter_map(|s| s.frames).map(|f| f.lost).sum();
        let lost = if missed > 0 { missed as f32 / (shown + missed) as f32 } else { 0.0 };
        let secs = Duration::from_secs;
        Report {
            level: if current >= STOP {
                Level::Stopped
            } else if stops.len() >= 2 || stopped >= secs(4) || lost >= 0.05 {
                Level::Unstable
            } else {
                Level::Stable
            },
            stops: stops.len(),
            stopped,
            lost,
            poor: current >= secs(8) || stops.len() >= 3 || stopped >= secs(10) || (lost >= 0.15 && watched >= secs(15)),
            trouble: if watched.is_zero() { 0.0 } else { stopped.as_secs_f32() / watched.as_secs_f32() } + lost,
        }
    }
}

/// Frames since the last look. Players start counting again for a new stream.
fn grown(before: Option<Frames>, now: Option<Frames>) -> Option<Frames> {
    let (before, now) = (before?, now?);
    let since = |before: u64, now: u64| now.checked_sub(before).unwrap_or(now);
    Some(Frames { shown: since(before.shown, now.shown), lost: since(before.lost, now.lost) })
}

/// Chooses the version to go on with when one fails or plays badly. Every
/// version gets one go. When all of them had theirs, it settles on the least
/// bad one for a while: then the user's own connection is likely the problem,
/// and hopping on would only add interruptions.
#[derive(Default)]
pub struct VersionHopper {
    /// The versions' addresses, best first.
    versions: Vec<String>,
    tried: HashMap<String, f32>,
    rests_until: Option<Instant>,
}

impl VersionHopper {
    /// The trouble of a version that didn't play at all.
    pub const FAILED: f32 = f32::INFINITY;

    pub fn new(versions: Vec<String>) -> Self {
        Self { versions, ..Default::default() }
    }

    pub fn has_choice(&self) -> bool {
        self.versions.len() > 1
    }

    pub fn resting(&self, now: Instant) -> bool {
        self.rests_until.is_some_and(|t| now < t)
    }

    /// The version to play instead of `current`; None when none is better.
    pub fn leave(&mut self, current: &str, trouble: f32, now: Instant) -> Option<String> {
        if self.rests_until.is_some() && !self.resting(now) {
            self.tried.clear();
            self.rests_until = None;
        }
        self.tried.insert(current.to_string(), trouble);
        if let Some(fresh) = self.versions.iter().find(|v| !self.tried.contains_key(*v)) {
            return Some(fresh.clone());
        }
        self.rests_until = Some(now + REST);
        let opened = self.tried.iter().filter(|(_, t)| t.is_finite());
        opened.min_by(|a, b| a.1.total_cmp(b.1)).map(|(v, _)| v.clone()).filter(|v| v != current)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Viewer {
        health: StreamHealth,
        now: Instant,
        frames: Frames,
    }

    impl Viewer {
        fn new() -> Self {
            Self { health: StreamHealth::default(), now: Instant::now(), frames: Frames::default() }
        }

        /// Looks twice a second for `secs`, with this many frames each time.
        fn watch(&mut self, secs: f32, playing: bool, shown: u64, lost: u64) -> Report {
            let mut report = Report::default();
            for _ in 0..(secs * 2.0) as usize {
                self.now += Duration::from_millis(500);
                self.frames = Frames { shown: self.frames.shown + shown, lost: self.frames.lost + lost };
                report = self.health.observe(self.now, playing, Some(self.frames));
            }
            report
        }

        fn plays(&mut self, secs: f32) -> Report {
            self.watch(secs, true, 12, 0)
        }

        fn stalls(&mut self, secs: f32) -> Report {
            self.watch(secs, false, 0, 0)
        }
    }

    #[test]
    fn a_steady_stream_is_stable_and_a_short_dip_does_not_count() {
        let mut v = Viewer::new();
        v.plays(30.0);
        v.stalls(0.5);
        assert_eq!(v.plays(10.0), Report::default());
    }

    #[test]
    fn three_stops_in_a_minute_are_too_many() {
        let mut v = Viewer::new();
        for _ in 0..2 {
            v.plays(10.0);
            v.stalls(2.0);
        }
        let two = v.plays(5.0);
        assert_eq!((two.level, two.stops, two.stopped, two.poor), (Level::Unstable, 2, Duration::from_secs(5), false));
        v.stalls(2.0);
        assert!(v.plays(1.0).poor);
        assert_eq!(v.plays(61.0).level, Level::Stable);
    }

    #[test]
    fn one_long_stop_is_enough() {
        let mut v = Viewer::new();
        v.plays(20.0);
        assert_eq!(v.stalls(4.0).level, Level::Stopped);
        assert!(!v.stalls(3.0).poor);
        assert!(v.stalls(2.0).poor);
    }

    #[test]
    fn a_frozen_picture_is_a_stop_unless_there_is_no_picture() {
        let mut v = Viewer::new();
        v.plays(20.0);
        assert_eq!(v.watch(1.0, true, 0, 0).level, Level::Stable);
        let frozen = v.watch(1.0, true, 0, 0);
        assert_eq!((frozen.level, frozen.stopped), (Level::Stopped, Duration::from_secs(2)));
        assert!(v.watch(8.0, true, 0, 0).poor);

        let (mut radio, start) = (StreamHealth::default(), Instant::now());
        for half_secs in 0..60 {
            assert_eq!(radio.observe(start + Duration::from_millis(500 * half_secs), true, None), Report::default());
        }
    }

    #[test]
    fn a_crawling_picture_is_a_stop_unless_it_never_moved_faster() {
        let mut v = Viewer::new();
        v.plays(20.0);
        assert_eq!(v.watch(4.0, true, 1, 0).level, Level::Stopped);
        assert_eq!(Viewer::new().watch(30.0, true, 1, 0), Report::default());
    }

    #[test]
    fn losing_many_frames_is_poor_once_it_lasts() {
        let mut v = Viewer::new();
        assert!(!v.watch(10.0, true, 9, 3).poor);
        let r = v.watch(10.0, true, 9, 3);
        assert!(r.poor);
        assert_eq!(r.lost, 0.25);
    }

    #[test]
    fn a_pause_does_not_count() {
        let mut v = Viewer::new();
        v.plays(10.0);
        v.health.pause();
        v.now += WINDOW;
        assert_eq!(v.plays(5.0).stops, 0);
    }

    fn hopper(versions: &[&str]) -> VersionHopper {
        VersionHopper::new(versions.iter().map(|v| v.to_string()).collect())
    }

    #[test]
    fn each_version_gets_one_go_then_the_least_bad_one_stays() {
        let (mut h, now) = (hopper(&["4K", "FHD", "HD"]), Instant::now());
        assert_eq!(h.leave("4K", 0.3, now).as_deref(), Some("FHD"));
        assert_eq!(h.leave("FHD", 0.1, now).as_deref(), Some("HD"));
        assert!(!h.resting(now));
        assert_eq!(h.leave("HD", 0.5, now).as_deref(), Some("FHD"));
        assert!(h.resting(now));
        // Conditions may have changed later.
        assert!(!h.resting(now + REST));
        assert_eq!(h.leave("FHD", 0.4, now + REST).as_deref(), Some("4K"));
    }

    #[test]
    fn it_stays_when_the_others_were_worse_or_failed() {
        let now = Instant::now();
        let mut h = hopper(&["4K", "HD"]);
        assert_eq!(h.leave("4K", 0.5, now).as_deref(), Some("HD"));
        assert_eq!(h.leave("HD", 0.2, now), None);

        let mut h = hopper(&["4K", "FHD", "HD"]);
        assert_eq!(h.leave("4K", 0.2, now).as_deref(), Some("FHD"));
        assert_eq!(h.leave("FHD", VersionHopper::FAILED, now).as_deref(), Some("HD"));
        assert_eq!(h.leave("HD", VersionHopper::FAILED, now).as_deref(), Some("4K"));
        assert_eq!(h.leave("4K", VersionHopper::FAILED, now), None);
        assert_eq!(hopper(&["only"]).leave("only", 0.5, now), None);
    }
}
