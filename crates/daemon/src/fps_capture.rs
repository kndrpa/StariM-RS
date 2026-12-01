use prost::Message;
use stari_protocol::wire::{CaptureContent, CaptureOptions, FpsCapture, FpsCapturePoint};

const SAMPLE_INTERVAL_MS: u64 = 1_000;
// Leave room for the enclosing response below the 256 KiB protocol limit.
const PAGE_BYTES: usize = 224 * 1024;

#[derive(Default)]
pub(crate) struct Capture {
    generation: u64,
    next_sample_ms: u64,
    snapshot: FpsCapture,
    points: Vec<FpsCapturePoint>,
}

impl Capture {
    #[cfg(test)]
    fn start(&mut self, now: u64) -> bool {
        self.start_mode(now, false, test_capture_options(30))
    }

    #[cfg(test)]
    fn start_mode(&mut self, now: u64, detailed: bool, options: CaptureOptions) -> bool {
        let Some(next) = self.next_run(now, detailed, options) else {
            return false;
        };
        *self = next;
        true
    }

    pub(crate) fn next_run(
        &self,
        now: u64,
        detailed: bool,
        options: CaptureOptions,
    ) -> Option<Self> {
        if self.active(now) {
            return None;
        }
        let seconds = if detailed {
            options.duration_seconds.clamp(60, 1800)
        } else {
            options.duration_seconds.clamp(10, 600)
        };
        let content = if detailed {
            options.content()
        } else {
            CaptureContent::CaptureFpsOnly
        };
        Some(Self {
            generation: self.generation + 1,
            next_sample_ms: now,
            snapshot: FpsCapture {
                started_boottime_ms: now,
                deadline_boottime_ms: now + u64::from(seconds) * 1000,
                active: true,
                detailed,
                content: content as i32,
                ..Default::default()
            },
            points: Vec::new(),
        })
    }

    pub(crate) fn stop(&mut self, now: u64) -> bool {
        if !self.snapshot.active {
            return false;
        }
        self.snapshot.active = false;
        self.snapshot.stopped_boottime_ms = now.min(self.snapshot.deadline_boottime_ms);
        true
    }

    pub(crate) fn expire(&mut self, now: u64) -> bool {
        now >= self.snapshot.deadline_boottime_ms && self.stop(now)
    }

    pub(crate) fn active(&self, now: u64) -> bool {
        self.snapshot.active && now < self.snapshot.deadline_boottime_ms
    }

    pub(crate) fn due(&self, now: u64) -> Option<u64> {
        self.generation(now).filter(|_| now >= self.next_sample_ms)
    }

    pub(crate) fn next_sample_at(&self, now: u64) -> Option<u64> {
        self.generation(now).map(|_| self.next_sample_ms)
    }

    pub(crate) fn generation(&self, now: u64) -> Option<u64> {
        (self.active(now) && self.content() != CaptureContent::CaptureHardwareOnly)
            .then_some(self.generation)
    }

    pub(crate) fn is_detailed(&self) -> bool {
        self.snapshot.detailed
    }

    pub(crate) fn content(&self) -> CaptureContent {
        self.snapshot.content()
    }

    pub(crate) fn records_hardware(&self, now: u64) -> bool {
        self.active(now) && self.is_detailed() && self.content() != CaptureContent::CaptureFpsOnly
    }

    pub(crate) fn queued(&mut self, generation: u64, now: u64) {
        if self.due(now) == Some(generation) {
            self.next_sample_ms = now + SAMPLE_INTERVAL_MS;
        }
    }

    pub(crate) fn add(&mut self, generation: u64, point: FpsCapturePoint) {
        if generation != self.generation || !self.active(point.boottime_ms) {
            return;
        }
        if self.is_detailed() {
            return; // Detailed points are streamed to the journal.
        }
        if point.encoded_len() + 5 > PAGE_BYTES {
            self.snapshot.skipped_points += 1;
            return;
        }
        self.points.push(point);
    }

    pub(crate) fn snapshot(&self) -> FpsCapture {
        self.snapshot.clone()
    }

    pub(crate) fn page(&self, offset: usize) -> FpsCapture {
        let mut page = self.snapshot();
        let mut bytes = 0;
        for (index, point) in self.points.iter().enumerate().skip(offset) {
            bytes += point.encoded_len() + 5;
            if bytes > PAGE_BYTES {
                page.next_offset = index as u32;
                break;
            }
            page.points.push(point.clone());
        }
        page
    }

    pub(crate) fn started(&self) -> u64 {
        self.snapshot.started_boottime_ms
    }

    pub(crate) fn deadline(&self, now: u64) -> u64 {
        if self.active(now) {
            self.snapshot.deadline_boottime_ms
        } else {
            0
        }
    }
}

#[cfg(test)]
fn test_capture_options(duration_seconds: u32) -> CaptureOptions {
    CaptureOptions {
        duration_seconds,
        ..Default::default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detailed_mode_expires_six_minutes_after_start_without_growing_the_reply() {
        let mut capture = Capture::default();
        assert!(capture.start_mode(1000, true, test_capture_options(360)));
        let generation = capture.generation(1000).unwrap();
        capture.add(
            generation,
            FpsCapturePoint {
                boottime_ms: 2_000,
                ..Default::default()
            },
        );
        assert!(capture.snapshot().detailed);
        assert!(capture.snapshot().points.is_empty());
        assert_eq!(capture.deadline(2000), 361_000);
        assert!(capture.expire(361_000));
        assert_eq!(capture.snapshot().stopped_boottime_ms, 361_000);
    }

    #[test]
    fn records_at_most_once_a_second_and_stops_at_deadline() {
        let mut capture = Capture::default();
        assert!(capture.start(1_000));
        assert!(!capture.start(1_001));
        let generation = capture.due(1_000).unwrap();
        capture.queued(generation, 1_000);
        assert!(capture.due(1_999).is_none());
        assert_eq!(capture.due(2_000), Some(generation));
        assert!(capture.expire(31_235));
        assert_eq!(capture.snapshot().stopped_boottime_ms, 31_000);
        assert!(capture.due(31_235).is_none());
    }

    #[test]
    fn custom_fps_capture_and_detailed_contents_keep_separate_demands() {
        let mut capture = Capture::default();
        let options = |duration_seconds, content: CaptureContent| CaptureOptions {
            duration_seconds,
            content: content as i32,
        };
        assert!(capture.start_mode(
            1_000,
            false,
            options(900, CaptureContent::CaptureHardwareOnly)
        ));
        assert_eq!(capture.deadline(1_000), 601_000);
        assert_eq!(capture.content(), CaptureContent::CaptureFpsOnly);
        assert!(capture.due(1_000).is_some());
        capture.stop(2_000);
        assert!(capture.start_mode(2_000, true, options(180, CaptureContent::CaptureFpsOnly)));
        assert!(!capture.records_hardware(2_000));
        assert!(capture.due(2_000).is_some());
        assert!(!capture.start_mode(3_000, true, options(900, CaptureContent::CaptureAll)));
        assert_eq!(capture.deadline(3_000), 182_000);
    }

    #[test]
    fn restart_rejects_late_jobs_and_large_capture_exports_in_bounded_pages() {
        let mut capture = Capture::default();
        capture.start(1_000);
        let previous = capture.due(1_000).unwrap();
        capture.stop(1_100);
        capture.start(1_100);
        let current = capture.due(1_100).unwrap();
        let point = FpsCapturePoint {
            boottime_ms: 1_500,
            selection_reason: "0".repeat(10 * 1024),
            ..Default::default()
        };
        capture.add(previous, point.clone());
        assert!(capture.page(0).points.is_empty());
        for _ in 0..220 {
            capture.add(current, point.clone());
        }
        assert!(220 * point.encoded_len() > 2_000_000);
        assert!(capture.active(1_500));
        assert_eq!(capture.snapshot().skipped_points, 0);
        capture.add(
            current,
            FpsCapturePoint {
                selection_reason: "0".repeat(PAGE_BYTES),
                ..point
            },
        );
        assert!(capture.active(1_500));
        assert_eq!(capture.snapshot().skipped_points, 1);
        let mut offset = 0;
        let mut count = 0;
        loop {
            let page = capture.page(offset);
            assert!(page.encoded_len() < stari_protocol::MAX_FRAME);
            count += page.points.len();
            if page.next_offset == 0 {
                break;
            }
            offset = page.next_offset as usize;
        }
        assert_eq!(count, 220);
    }
}
