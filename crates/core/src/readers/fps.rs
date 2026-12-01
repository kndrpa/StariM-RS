use super::{Collector, base, boottime_ms, missing};
use stari_protocol::wire::{FpsEvidence, Quality, Sample};
use std::{
    fmt::Write,
    time::{Duration, Instant},
};

impl Collector {
    pub(super) fn discover_panels(&mut self) {
        // DRM connector/CRTC names differ between vendors; discover only direct
        // measured_fps nodes under the bounded DRM class directory.
        for entry in self.entries("/sys/class/drm") {
            let name = entry.file_name().to_string_lossy().to_string();
            if name.starts_with("card") {
                let base = format!("/sys/class/drm/{name}");
                for path in [
                    format!("{base}/measured_fps"),
                    format!("{base}/panel/measured_fps"),
                ] {
                    if self.read(&path).is_ok() && !self.panel_fps_paths.contains(&path) {
                        self.panel_fps_paths.push(path);
                    }
                }
                let device = format!("{base}/device");
                for child in self.entries(&device) {
                    let child = child.file_name().to_string_lossy().to_string();
                    for path in [
                        format!("{device}/{child}/measured_fps"),
                        format!("{device}/{child}/panel/measured_fps"),
                    ] {
                        if self.read(&path).is_ok() && !self.panel_fps_paths.contains(&path) {
                            self.panel_fps_paths.push(path);
                        }
                    }
                }
            }
        }
    }

    pub fn capture_fps(&mut self, foreground: Option<&str>) -> (Sample, Sample) {
        let started = boottime_ms();
        let mut fpsgo = self.fps_sample(foreground, true);
        recorded_sample_time(&mut fpsgo, started);
        let started = boottime_ms();
        let mut panel = self.panel_sample(true);
        recorded_sample_time(&mut panel, started);
        (fpsgo, panel)
    }
    pub(super) fn panel_sample(&mut self, evidence: bool) -> Sample {
        let read_node = |collector: &Self, path: &str| {
            let text = collector.read(path).ok()?;
            let value = parse_measured_fps(&text)?;
            let mut sample = fps_value(value, "panel", path, "Panel measured FPS");
            if evidence {
                sample.fps_evidence = Some(FpsEvidence {
                    observed_id: path.into(),
                    raw: bounded_text(text.lines().next().unwrap_or_default(), 800),
                    ..Default::default()
                });
            }
            Some(sample)
        };
        // The four original StariMonitor nodes come first, then discovered vendor variants.
        let previous = self.panel_fps_selected.take();
        let mut zero = None;
        if let Some(index) = previous {
            let path = &self.panel_fps_paths[index];
            if let Some(sample) = read_node(self, path) {
                if sample.value > 0.0 {
                    self.panel_fps_selected = Some(index);
                    return sample;
                }
                zero = Some(sample);
            }
        }
        for (index, path) in self.panel_fps_paths.iter().enumerate() {
            if Some(index) == previous {
                continue;
            }
            if let Some(sample) = read_node(self, path) {
                if sample.value > 0.0 {
                    self.panel_fps_selected = Some(index);
                    return sample;
                }
                zero.get_or_insert(sample);
            }
        }
        if let Some(mut sample) = zero {
            sample.quality = Quality::Unavailable as i32;
            sample.detail = "Readable panel nodes report zero; no active panel identified".into();
            return sample;
        }
        missing("fps", "No readable panel FPS node with a recognized value")
    }
    pub(super) fn fps_sample(&mut self, foreground: Option<&str>, evidence: bool) -> Sample {
        let Some(package) = foreground else {
            return missing("fps", "FPSGO needs the foreground app");
        };
        let read_table = |collector: &Self, path: &str| {
            let text = collector.read(path).ok()?;
            let mut raw = String::new();
            let reading = inspect_fpsgo(&text, package, evidence.then_some(&mut raw), |tid| {
                collector.read(&format!("/proc/{tid}/cmdline")).ok()
            });
            Some((reading, raw))
        };
        let make_sample = |path: &str, (reading, mut raw): (Option<FpsgoReading>, String)| {
            let (value, detail, rows) = match reading {
                Some(FpsgoReading::Matched(row)) => (
                    Some(row.value),
                    "FPSGO: matched foreground process",
                    vec![row],
                ),
                Some(FpsgoReading::Missing) => (
                    None,
                    "FPSGO has no currentFPS row for the foreground app",
                    vec![],
                ),
                Some(FpsgoReading::Ambiguous(rows)) => (
                    None,
                    "FPSGO has conflicting currentFPS rows for the foreground app",
                    rows,
                ),
                None => (None, "FPSGO table has an unrecognized header", vec![]),
            };
            let mut sample = fps_value(value.unwrap_or(0.0), "mtk.fpsgo", path, detail);
            if value.is_none() {
                sample.quality = Quality::Unavailable as i32;
            }
            sample.text = package.into();
            if evidence {
                let observed_id = match rows.first() {
                    Some(row) if value.is_some() => format!("tid={} {}", row.tid, row.identity),
                    Some(_) => "multiple foreground TIDs".into(),
                    None => String::new(),
                };
                for row in rows.iter().take(4) {
                    let _ = writeln!(raw, "foreground: {}", bounded_text(&row.raw, 160));
                }
                sample.fps_evidence = Some(FpsEvidence {
                    observed_id: bounded_text(&observed_id, 320),
                    raw: bounded_text(&raw, 1600),
                    ..Default::default()
                });
            }
            sample
        };
        let now = Instant::now();
        if self.fpsgo_foreground != package {
            self.fpsgo_foreground.clear();
            self.fpsgo_foreground.push_str(package);
            self.fps_probe = now;
        }
        let selected = self.fpsgo_selected;
        let mut fallback = None;
        let mut unrecognized = None;
        if let Some(index) = selected {
            let path = &self.fpsgo_paths[index];
            match read_table(self, path) {
                Some(rate) if rate.0.is_some() => {
                    if matches!(rate.0, Some(FpsgoReading::Matched(_))) || now < self.fps_probe {
                        return make_sample(path, rate);
                    }
                    fallback = Some((index, rate));
                }
                readable => {
                    if evidence {
                        unrecognized = readable.map(|rate| (index, rate));
                    }
                    self.fpsgo_selected = None;
                    self.fps_probe = now;
                }
            }
        }
        if now < self.fps_probe {
            return missing("fps", "No readable FPSGO source");
        }
        for (index, path) in self.fpsgo_paths.iter().enumerate() {
            if selected == Some(index) {
                continue;
            }
            if let Some(rate) = read_table(self, path) {
                if rate.0.is_none() {
                    if evidence && unrecognized.is_none() {
                        unrecognized = Some((index, rate));
                    }
                    continue;
                }
                if matches!(rate.0, Some(FpsgoReading::Matched(_))) {
                    self.fpsgo_selected = Some(index);
                    self.fps_probe = now + Duration::from_secs(3);
                    return make_sample(path, rate);
                }
                if fallback.is_none()
                    || (matches!(rate.0, Some(FpsgoReading::Ambiguous(_)))
                        && matches!(fallback, Some((_, (Some(FpsgoReading::Missing), _)))))
                {
                    fallback = Some((index, rate));
                }
            }
        }
        if let Some((index, rate)) = fallback {
            self.fpsgo_selected = Some(index);
            self.fps_probe = now + Duration::from_secs(3);
            return make_sample(&self.fpsgo_paths[index], rate);
        }
        self.fps_probe = now + Duration::from_secs(30);
        if let Some((index, rate)) = unrecognized {
            return make_sample(&self.fpsgo_paths[index], rate);
        }
        missing("fps", "No readable FPSGO source")
    }
}

fn recorded_sample_time(sample: &mut Sample, started: u64) {
    let finished = boottime_ms();
    sample.boottime_ms = finished;
    let evidence = sample.fps_evidence.get_or_insert_with(FpsEvidence::default);
    evidence.window_start_boottime_ms = started;
    evidence.window_end_boottime_ms = finished;
}
fn fps_value(value: f64, adapter: &str, path: &str, detail: &str) -> Sample {
    let mut sample = base("fps", "fps", &format!("{adapter}:{path}"));
    sample.value = value;
    sample.detail = detail.into();
    sample
}
fn bounded_text(text: &str, max_bytes: usize) -> String {
    text[..text.floor_char_boundary(max_bytes.min(text.len()))].into()
}

fn parse_measured_fps(text: &str) -> Option<f64> {
    let line = text.lines().next()?.trim();
    let token = line
        .as_bytes()
        .windows(3)
        .enumerate()
        .find_map(|(offset, name)| {
            if !name.eq_ignore_ascii_case(b"fps")
                || (offset > 0
                    && (line.as_bytes()[offset - 1].is_ascii_alphanumeric()
                        || line.as_bytes()[offset - 1] == b'_'))
            {
                return None;
            }
            let tail = line[offset + 3..].trim_start();
            let value = tail.strip_prefix([':', '='])?.trim_start();
            let end = value
                .find(|c: char| !c.is_ascii_digit() && c != '.')
                .unwrap_or(value.len());
            let next = value[end..].chars().next();
            if next.is_some_and(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '+' | '-')) {
                return None;
            }
            Some(&value[..end])
        })
        .unwrap_or(line);
    let (whole, fractional) = token.split_once('.').unwrap_or((token, "0"));
    if whole.is_empty()
        || fractional.is_empty()
        || !whole.bytes().all(|c| c.is_ascii_digit())
        || !fractional.bytes().all(|c| c.is_ascii_digit())
    {
        return None;
    }
    let value = token.parse::<f64>().ok()?;
    (value < 1000.0).then_some(value)
}

#[derive(Debug, PartialEq)]
struct FpsgoRow {
    value: f64,
    tid: u32,
    identity: String,
    raw: String,
}

#[derive(Debug, PartialEq)]
enum FpsgoReading {
    Matched(FpsgoRow),
    Missing,
    Ambiguous(Vec<FpsgoRow>),
}

// None denotes an unrecognized header, separate from a recognized table without a match.
#[cfg(test)]
fn parse_fpsgo(
    text: &str,
    package: &str,
    process_name: impl FnMut(u32) -> Option<String>,
) -> Option<FpsgoReading> {
    inspect_fpsgo(text, package, None, process_name)
}

fn inspect_fpsgo(
    text: &str,
    package: &str,
    mut evidence: Option<&mut String>,
    mut process_name: impl FnMut(u32) -> Option<String>,
) -> Option<FpsgoReading> {
    let mut lines = text.lines();
    let header = lines.find_map(|line| {
        let columns: Vec<_> = line.split_whitespace().collect();
        let tid = columns.iter().position(|column| *column == "tid")?;
        let name = columns.iter().position(|column| *column == "name")?;
        let fps = columns.iter().position(|column| *column == "currentFPS")?;
        Some((line, tid, name, fps))
    });
    let Some((header, tid_column, name_column, fps_column)) = header else {
        if let Some(raw) = evidence {
            for line in text.lines().filter(|line| !line.trim().is_empty()).take(4) {
                let _ = writeln!(raw, "unrecognized: {}", bounded_text(line, 140));
            }
        }
        return None;
    };
    if let Some(raw) = evidence.as_deref_mut() {
        let _ = writeln!(raw, "header: {}", bounded_text(header, 160));
    }
    let mut rows = Vec::new();
    let mut scanned = 0;
    let mut valid = 0;
    let mut unreadable_owner = 0;
    for line in lines.take(128) {
        scanned += 1;
        let columns: Vec<_> = line.split_whitespace().collect();
        let Some(tid) = columns
            .get(tid_column)
            .and_then(|field| field.parse::<u32>().ok())
        else {
            continue;
        };
        if columns.len() <= name_column.max(fps_column) {
            continue;
        }
        // If a kernel build omits process-name data, fixed-column fallback can
        // accidentally read targetFPS. Reject numeric names for that reason.
        if columns[name_column].parse::<f64>().is_ok() {
            continue;
        }
        let Ok(value) = columns[fps_column].parse::<f64>() else {
            continue;
        };
        if !(0.0..=1000.0).contains(&value) {
            continue;
        }
        // A render-thread name can be truncated or unrelated to its app.
        let command = process_name(tid);
        let owner = command
            .as_deref()
            .and_then(|cmd| cmd.split('\0').next())
            .filter(|name| !name.is_empty());
        let name = owner.unwrap_or(columns[name_column]);
        valid += 1;
        unreadable_owner += usize::from(owner.is_none());
        if valid <= 4
            && let Some(raw) = evidence.as_deref_mut()
        {
            // cmdline is used for matching only. Unrelated command lines are not recorded.
            let match_kind = if name.split(':').next() == Some(package) {
                "foreground"
            } else if owner.is_some() {
                "other_process"
            } else {
                "owner_unavailable"
            };
            let _ = writeln!(raw, "row({match_kind}): {}", bounded_text(line, 140));
        }
        if name.split(':').next() == Some(package) {
            rows.push(FpsgoRow {
                value,
                tid,
                identity: name.into(),
                raw: bounded_text(line, 300),
            });
        }
    }
    if let Some(raw) = evidence {
        let _ = writeln!(
            raw,
            "scanned={scanned} valid={valid} foreground_matches={} owner_unavailable={unreadable_owner}",
            rows.len()
        );
    }
    let Some(first) = rows.first() else {
        return Some(FpsgoReading::Missing);
    };
    // Multiple render threads can report the same rate. Different rates cannot yet
    // be attributed to a main game layer on an unverified ROM.
    if rows.iter().any(|row| row.value != first.value) {
        return Some(FpsgoReading::Ambiguous(rows));
    }
    Some(FpsgoReading::Matched(rows.swap_remove(0)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fpsgo_reports_unmatched_rows_without_recording_other_process_cmdlines() {
        let mut raw = String::new();
        let result = inspect_fpsgo(
            "tid name currentFPS targetFPS\n7 ADPF 120 120\n8 RenderThread 30 60\n",
            "app.game",
            Some(&mut raw),
            |tid| (tid == 7).then(|| "other.app\0private-argument".into()),
        );
        assert_eq!(result, Some(FpsgoReading::Missing));
        assert!(raw.contains("row(other_process): 7 ADPF 120 120"));
        assert!(raw.contains("row(owner_unavailable): 8 RenderThread 30 60"));
        assert!(raw.contains("valid=2 foreground_matches=0 owner_unavailable=1"));
        assert!(!raw.contains("private-argument") && !raw.contains("other.app"));
    }
    use std::fs;
    #[test]
    fn fps_parsers_distinguish_mtk_app_rate_from_panel_rate() {
        let table = "tid bufID name currentFPS targetFPS FPS_margin\n19158 0x900 RenderThread 30 120 0\n19159 0x900 app.menu 120 120 0\ndfps_ceiling:120\n";
        assert!(matches!(
            parse_fpsgo(table, "app.game", |tid| (tid == 19158)
                .then(|| "app.game:render\0".into())),
            Some(FpsgoReading::Matched(FpsgoRow {
                value: 30.0,
                tid: 19158,
                ..
            }))
        ));
        assert_eq!(
            parse_fpsgo(table, "app.game", |_| None),
            Some(FpsgoReading::Missing)
        );
        assert!(matches!(
            parse_fpsgo(
                "tid name currentFPS targetFPS\n9 app.game 0 120\n",
                "app.game",
                |_| None
            ),
            Some(FpsgoReading::Matched(FpsgoRow { value: 0.0, .. }))
        ));
        assert_eq!(
            parse_fpsgo("not an fpsgo table", "app.game", |_| None),
            None
        );
        assert_eq!(
            parse_measured_fps("fps: 59.8 duration:1000000 frame_count:60"),
            Some(59.8)
        );
        assert_eq!(
            parse_measured_fps("fps: 0.0 duration:1000000 frame_count:0"),
            Some(0.0)
        );
        assert_eq!(parse_measured_fps("120"), Some(120.0));
        assert_eq!(parse_measured_fps("FPS = 59.8 count: 60"), Some(59.8));
        assert_eq!(parse_measured_fps("mode 120 count 6"), None);
        assert_eq!(parse_measured_fps("targetfps:120"), None);

        let conflicting =
            "name targetFPS tid currentFPS\napp.game 120 10 30\napp.game:video 120 20 120\n";
        assert!(matches!(parse_fpsgo(conflicting, "app.game", |_| None),
            Some(FpsgoReading::Ambiguous(rows)) if rows.len() == 2));
    }
    #[test]
    fn fps_reader_keeps_fpsgo_and_panel_modes_separate() {
        let root = std::env::temp_dir().join(format!("stari-fps-{}", std::process::id()));
        let fpsgo = root.join("sys/kernel/fpsgo/fstb/fpsgo_status");
        let panel = root.join("sys/class/graphics/fb0/measured_fps");
        fs::create_dir_all(fpsgo.parent().unwrap()).unwrap();
        fs::create_dir_all(panel.parent().unwrap()).unwrap();
        fs::write(
            &fpsgo,
            "tid name currentFPS targetFPS\n1001 com.game 45 60\n",
        )
        .unwrap();
        fs::write(&panel, "fps: 59.5 duration:1000000 frame_count:60").unwrap();
        let mut collector = Collector::at(root.clone());
        let (first, first_panel) = collector.capture_fps(Some("com.game"));
        assert_eq!(first.value, 45.0);
        assert!(first.source.starts_with("mtk.fpsgo:"));
        assert!(first.fps_evidence.unwrap().observed_id.contains("tid=1001"));
        assert_eq!(
            first_panel.fps_evidence.unwrap().raw,
            "fps: 59.5 duration:1000000 frame_count:60"
        );
        fs::remove_file(&fpsgo).unwrap();
        // The vanished selected node is retried only after the lightweight probe interval.
        collector.fps_probe = Instant::now();
        let next = collector.fps_sample(Some("com.game"), false);
        assert_eq!(next.quality, Quality::Unavailable as i32);
        let panel_sample = collector.panel_sample(false);
        assert_eq!(panel_sample.value, 59.5);
        assert!(panel_sample.source.starts_with("panel:"));
        assert!(collector.panel_fps_selected.is_some());
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn fpsgo_uses_a_matching_node_after_a_recognized_empty_table() {
        let root = std::env::temp_dir().join(format!("stari-fps-vendor-{}", std::process::id()));
        let first = root.join("sys/kernel/fpsgo/fstb/fpsgo_status");
        let second = root.join("proc/perfmgr/fstb/fpsgo_status");
        for node in [&first, &second] {
            fs::create_dir_all(node.parent().unwrap()).unwrap();
        }
        let header = "tid name currentFPS targetFPS\n";
        fs::write(first, format!("{header}1002 com.background 120 120\n")).unwrap();
        fs::write(second, format!("{header}1001 com.game 45.5 60\n")).unwrap();
        let mut collector = Collector::at(root.clone());
        let sample = collector.fps_sample(Some("com.game"), false);
        assert_eq!(sample.quality, Quality::Valid as i32);
        assert_eq!(sample.value, 45.5);
        assert!(sample.source.contains("/proc/perfmgr/"));
        assert_eq!(parse_measured_fps("fps:59.94, mode:2"), Some(59.94));
        assert_eq!(parse_measured_fps("fps:1000"), None);
        fs::remove_dir_all(root).unwrap();
    }
}
