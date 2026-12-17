use prost::Message;
use stari_protocol::wire::{
    CaptureContent, CaptureOptions, FpsCapture, FpsCapturePoint, FpsSummaryPage, FpsSummaryRow,
    FpsSummarySource, Quality,
};
use std::cell::OnceCell;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;

const SAMPLE_INTERVAL_MS: u64 = 1_000;
// Leave room for the enclosing response below the 256 KiB protocol limit.
const PAGE_BYTES: usize = 224 * 1024;
// Allow for JSON field names and up to six output bytes per escaped input byte
// within the diagnostic reader's 2 MiB line limit.
const MAX_EXPORT_POINT_BYTES: usize = 320 * 1024;

#[derive(Default)]
pub(crate) struct Capture {
    generation: u64,
    next_sample_ms: u64,
    snapshot: FpsCapture,
    points: Vec<Arc<FpsCapturePoint>>,
    summary: OnceCell<Vec<FpsSummaryRow>>,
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
            summary: OnceCell::new(),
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
        (self.active(now)
            && matches!(
                self.content(),
                CaptureContent::CaptureAll | CaptureContent::CaptureFpsOnly
            ))
        .then_some(self.generation)
    }

    pub(crate) fn is_detailed(&self) -> bool {
        self.snapshot.detailed
    }

    pub(crate) fn content(&self) -> CaptureContent {
        self.snapshot.content()
    }

    pub(crate) fn passive(&self, now: u64) -> bool {
        self.active(now) && self.content() == CaptureContent::CapturePassive
    }

    pub(crate) fn records_hardware(&self, now: u64) -> bool {
        self.active(now)
            && self.is_detailed()
            && matches!(
                self.content(),
                CaptureContent::CaptureAll | CaptureContent::CaptureHardwareOnly
            )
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
        if point.encoded_len() > MAX_EXPORT_POINT_BYTES {
            self.snapshot.skipped_points += 1;
            return;
        }
        self.points.push(Arc::new(point));
    }

    pub(crate) fn snapshot(&self) -> FpsCapture {
        self.snapshot
    }

    #[cfg(any(target_os = "android", test))]
    pub(crate) fn export_snapshot(&self) -> (FpsCapture, Vec<Arc<FpsCapturePoint>>) {
        (self.snapshot(), self.points.clone())
    }

    pub(crate) fn summary_page(&self, offset: usize) -> FpsSummaryPage {
        let mut page = FpsSummaryPage {
            started_boottime_ms: self.started(),
            ..Default::default()
        };
        if self.snapshot.active {
            return page;
        }
        let mut bytes = 0;
        let rows = self.summary.get_or_init(|| summarize(&self.points));
        for (index, row) in rows.iter().enumerate().skip(offset) {
            bytes += row.encoded_len() + 5;
            if bytes > PAGE_BYTES {
                page.next_offset = index as u32;
                break;
            }
            page.rows.push(row.clone());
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

#[derive(Default)]
struct FpsStats {
    timestamps: HashSet<u64>,
    sum: f64,
    peak: f64,
}

fn summarize(points: &[Arc<FpsCapturePoint>]) -> Vec<FpsSummaryRow> {
    use FpsSummarySource::*;

    let mut positions = HashMap::new();
    let mut groups = Vec::<(_, FpsStats)>::new();
    for point in points {
        let app = point
            .foreground
            .as_ref()
            .map_or("", |task| task.package_name.trim());
        for candidate in &point.candidates {
            let Some(sample) = &candidate.sample else {
                continue;
            };
            if sample.quality() != Quality::Valid
                || sample.source.trim().is_empty()
                || !sample.value.is_finite()
                || sample.value < 0.
                || (app.is_empty()
                    && !matches!(candidate.mode.as_str(), "panel_root" | "panel_systemui"))
            {
                continue;
            }
            let category = match (sample.source.as_str(), candidate.mode.as_str()) {
                ("panel:framework.mode", _) => FpsSummaryDisplayMode,
                ("surfaceflinger.latency", _) => FpsSummaryLayerLatency,
                ("surfaceflinger.timestats", _) => FpsSummaryLayerTimestats,
                (_, "task") => FpsSummaryTask,
                (_, "timestats") => FpsSummaryLayer,
                (_, "fpsgo") => FpsSummaryFpsgo,
                (_, "panel_root") => FpsSummaryPanelRoot,
                (_, "panel_systemui") => FpsSummaryPanelSystemui,
                _ => FpsSummaryUnknown,
            };
            let raw = if category == FpsSummaryUnknown {
                &sample.source
            } else {
                ""
            };
            let key = (app, category, raw);
            let index = *positions.entry(key).or_insert_with(|| {
                groups.push((key, FpsStats::default()));
                groups.len() - 1
            });
            let stats = &mut groups[index].1;
            if stats.timestamps.insert(sample.boottime_ms) {
                stats.sum += sample.value;
                stats.peak = stats.peak.max(sample.value);
            }
        }
    }
    groups
        .into_iter()
        .map(|((app, category, raw), stats)| FpsSummaryRow {
            app: app.into(),
            category: category as i32,
            raw_source: raw.into(),
            average: stats.sum / stats.timestamps.len() as f64,
            peak: stats.peak,
        })
        .collect()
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
    use stari_protocol::wire::{ForegroundTask, FpsCandidate, Sample};

    fn point(
        app: &str,
        mode: &str,
        time: u64,
        value: f64,
        source: &str,
        quality: Quality,
    ) -> FpsCapturePoint {
        FpsCapturePoint {
            foreground: Some(ForegroundTask {
                package_name: app.into(),
                ..Default::default()
            }),
            candidates: vec![FpsCandidate {
                mode: mode.into(),
                sample: Some(Sample {
                    boottime_ms: time,
                    value,
                    source: source.into(),
                    quality: quality as i32,
                    ..Default::default()
                }),
            }],
            ..Default::default()
        }
    }

    #[test]
    fn summary_deduplicates_valid_samples_and_preserves_source_groups() {
        use FpsSummarySource::*;
        use Quality::{Stale, Valid};
        let mut capture = Capture::default();
        assert!(capture.start(1000));
        capture.points = [
            point("game", "task", 1, 30., "task", Valid),
            point("game", "task", 1, 80., "task", Valid),
            point("game", "task", 2, 60., "task", Valid),
            point("game", "task", 3, 120., "task", Stale),
            point("game", "timestats", 2, 0., "timestats", Valid),
            point("launcher", "task", 2, 90., "task", Valid),
            point(
                "game",
                "panel_systemui",
                1,
                40.,
                "panel:systemui.node",
                Valid,
            ),
            point(
                "game",
                "panel_systemui",
                2,
                60.,
                "panel:systemui.node",
                Valid,
            ),
            point(
                "game",
                "panel_systemui",
                3,
                120.,
                "panel:framework.mode",
                Valid,
            ),
            point(
                "game",
                "panel_systemui",
                4,
                90.,
                "panel:framework.mode",
                Valid,
            ),
            point(
                "",
                "panel_root",
                1,
                48.,
                "panel:/sys/panel/dynamic_fps",
                Valid,
            ),
            point("", "task", 1, 45., "task", Valid),
            point("game", "timestats", 1, 30., "surfaceflinger.latency", Valid),
            point(
                "game",
                "timestats",
                1,
                60.,
                "surfaceflinger.timestats",
                Valid,
            ),
        ]
        .into_iter()
        .map(Arc::new)
        .collect();
        assert!(capture.summary_page(0).rows.is_empty());
        assert!(capture.summary.get().is_none());
        capture.stop(2_000);
        let page = capture.summary_page(0);
        assert_eq!(page.started_boottime_ms, 1000);
        assert_eq!(page.next_offset, 0);
        assert_eq!(
            page.rows
                .iter()
                .map(|row| (row.app.as_str(), row.category(), row.average, row.peak))
                .collect::<Vec<_>>(),
            [
                ("game", FpsSummaryTask, 45., 60.),
                ("game", FpsSummaryLayer, 0., 0.),
                ("launcher", FpsSummaryTask, 90., 90.),
                ("game", FpsSummaryPanelSystemui, 50., 60.),
                ("game", FpsSummaryDisplayMode, 105., 120.),
                ("", FpsSummaryPanelRoot, 48., 48.),
                ("game", FpsSummaryLayerLatency, 30., 30.),
                ("game", FpsSummaryLayerTimestats, 60., 60.),
            ]
        );
        let rows = capture.summary.get().unwrap();
        assert_eq!(capture.summary_page(1).rows, page.rows[1..]);
        assert!(std::ptr::eq(rows, capture.summary.get().unwrap()));
        assert!(capture.start(2_001));
        assert!(capture.summary.get().is_none());
        assert!(capture.summary_page(0).rows.is_empty());
    }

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
        assert!(capture.points.is_empty());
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
    fn passive_capture_never_requests_additional_samples() {
        let mut c = Capture::default();
        assert!(c.start_mode(
            1000,
            true,
            CaptureOptions {
                duration_seconds: 60,
                content: CaptureContent::CapturePassive as i32
            }
        ));
        assert!(c.passive(1001));
        assert!(c.due(1001).is_none());
        assert!(c.next_sample_at(1001).is_none());
        assert!(!c.records_hardware(1001));
        assert!(!c.passive(61000));
    }

    #[test]
    fn restart_rejects_late_jobs_and_keeps_the_previous_stream_snapshot() {
        use std::io::{self, Write};

        let mut capture = Capture::default();
        capture.start_mode(1_000, false, test_capture_options(600));
        let previous = capture.due(1_000).unwrap();
        for index in 0..220 {
            capture.add(
                previous,
                FpsCapturePoint {
                    boottime_ms: 1_000 + index * SAMPLE_INTERVAL_MS,
                    selection_reason: "0".repeat(if index == 0 { 230 * 1024 } else { 10 * 1024 }),
                    ..Default::default()
                },
            );
        }
        capture.stop(230_000);
        let (snapshot, points) = capture.export_snapshot();
        assert_eq!(snapshot.skipped_points, 0);
        capture.start(231_000);
        capture.add(
            previous,
            FpsCapturePoint {
                boottime_ms: 231_000,
                ..Default::default()
            },
        );
        assert!(capture.points.is_empty());

        struct Interrupted(Vec<u8>);
        impl Write for Interrupted {
            fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
                let accepted = bytes
                    .len()
                    .min((256 * 1024_usize).saturating_sub(self.0.len()));
                if accepted == 0 {
                    return Err(io::ErrorKind::BrokenPipe.into());
                }
                self.0.extend_from_slice(&bytes[..accepted]);
                Ok(accepted)
            }
            fn flush(&mut self) -> io::Result<()> {
                Ok(())
            }
        }
        let mut interrupted = Interrupted(Vec::new());
        let result = crate::fps_export::write(&snapshot, &points, &mut interrupted);
        assert_eq!(result.unwrap_err().kind(), io::ErrorKind::BrokenPipe);
        let partial = String::from_utf8(interrupted.0).unwrap();
        assert!(partial.lines().skip(2).any(|line| {
            serde_json::from_str::<serde_json::Value>(line.trim_start_matches(',')).is_ok()
        }));
        assert!(!partial.contains("=== FPS capture complete ==="));

        let mut output = Vec::new();
        crate::fps_export::write(&snapshot, &points, &mut output).unwrap();
        assert!(output.len() > 2_000_000);
        let text = std::str::from_utf8(&output).unwrap();
        let (_, body) = text.split_once('\n').unwrap();
        let (body, footer) = body.split_once("\n@").unwrap();
        let document: serde_json::Value = serde_json::from_str(body).unwrap();
        let rows = document["points"].as_array().unwrap();
        assert_eq!(rows.len(), 220);
        assert_eq!(
            rows[0]["selection_reason"].as_str().unwrap().len(),
            230 * 1024
        );
        assert_eq!(rows[219]["boottime_ms"], 220_000);
        assert!(footer.ends_with("=== FPS capture complete ===\n"));
    }
}
