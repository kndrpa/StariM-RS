use crate::platform;
use serde_json::{Value, json};
use stari_protocol::wire::{FpsCapturePoint, Quality, Sample};
use std::{
    collections::HashMap,
    fs::{self, OpenOptions},
    io::{self, BufRead, BufReader, Read, Seek, SeekFrom, Write},
    path::{Path, PathBuf},
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering::Relaxed},
        mpsc::{Sender, channel},
    },
    thread::JoinHandle,
    time::{Duration, SystemTime, UNIX_EPOCH},
};
use tokio::sync::oneshot;

// Two segments each for events and readings (14 MB); AppTimeline owns the other 2 MB.
const EVENT_SEGMENT: u64 = 4_000_000;
const READING_SEGMENT: u64 = 3_000_000;
const DEFAULT_AGE: Duration = Duration::from_secs(48 * 3600);
const ROTATION_AGE: Duration = Duration::from_secs(24 * 3600);
const MAX_QUEUED_EVENTS: usize = 256;

enum Command {
    Event(u32, Option<u64>, bool, Vec<u8>),
    Start(u32, u64, Vec<u8>, oneshot::Sender<io::Result<()>>),
    Stop(u32, u64, Vec<u8>),
    Flush(oneshot::Sender<()>),
}

pub(crate) struct Timeline {
    sender: Option<Sender<Command>>,
    queued_events: Arc<AtomicUsize>,
    worker: Option<JoinHandle<()>>,
}

impl Timeline {
    pub(crate) fn new(directory: PathBuf) -> Self {
        let (tx, rx) = channel();
        let queued_events = Arc::new(AtomicUsize::new(0));
        let pending = Arc::clone(&queued_events);
        let worker = std::thread::Builder::new()
            .name("Stari-Timeline".into())
            .spawn(move || {
                let mut recordings = HashMap::new();
                while let Ok(command) = rx.recv() {
                    if matches!(command, Command::Event(..)) {
                        pending.fetch_sub(1, Relaxed);
                    }
                    if let Err(error) = write_command(&directory, command, &mut recordings) {
                        tracing::warn!(%error, "diagnostic timeline write failed");
                    }
                }
            });
        Self {
            sender: worker.as_ref().ok().map(|_| tx),
            queued_events,
            worker: worker.ok(),
        }
    }

    pub(crate) fn record(&self, user: u32, kind: &str, data: Value) {
        self.send(Command::Event(
            user,
            None,
            kind == "readings",
            event(kind, data),
        ));
    }

    pub(crate) fn detail(&self, user: u32, started: u64, kind: &str, data: Value) {
        self.send(Command::Event(
            user,
            Some(started),
            false,
            event(kind, data),
        ));
    }

    pub(crate) fn start(
        &self,
        user: u32,
        started: u64,
        deadline: u64,
        content: stari_protocol::wire::CaptureContent,
    ) -> oneshot::Receiver<io::Result<()>> {
        let (ready, result) = oneshot::channel();
        self.send(Command::Start(
            user,
            started,
            event(
                "recording_started",
                json!({"started_ms": started, "deadline_ms": deadline, "content": content.as_str_name()}),
            ),
            ready,
        ));
        result
    }

    pub(crate) fn stop(&self, user: u32, started: u64, reason: &str) {
        self.send(Command::Stop(
            user,
            started,
            event("recording_stopped", json!({"reason": reason})),
        ));
    }

    pub(crate) fn flush(&self) -> oneshot::Receiver<()> {
        let (ready, result) = oneshot::channel();
        self.send(Command::Flush(ready));
        result
    }

    fn send(&self, command: Command) {
        let Some(tx) = &self.sender else { return };
        // Commands and events share FIFO ordering. A full event backlog may
        // drop samples, but must never drop a recording command.
        let event = matches!(command, Command::Event(..));
        if event
            && self
                .queued_events
                .try_update(Relaxed, Relaxed, |queued| {
                    (queued < MAX_QUEUED_EVENTS).then_some(queued + 1)
                })
                .is_err()
        {
            tracing::warn!("diagnostic timeline event dropped because its queue is full");
            return;
        }
        if tx.send(command).is_err() {
            if event {
                self.queued_events.fetch_sub(1, Relaxed);
            }
            tracing::warn!("diagnostic timeline queue unavailable");
        }
    }
}

impl Drop for Timeline {
    fn drop(&mut self) {
        drop(self.sender.take());
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
    }
}

fn event(kind: &str, data: Value) -> Vec<u8> {
    let time = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default();
    let mut line = json!({
        "wall_ms": time.as_millis() as u64, "boot_ms": platform::boottime_ms(),
        "kind": kind, "data": data,
    })
    .to_string()
    .into_bytes();
    line.push(b'\n');
    line
}

fn length(path: &Path) -> io::Result<u64> {
    match fs::metadata(path) {
        Ok(info) => Ok(info.len()),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(0),
        Err(error) => Err(error),
    }
}

fn append(path: &Path, line: &[u8]) -> io::Result<()> {
    OpenOptions::new()
        .append(true)
        .create(true)
        .open(path)?
        .write_all(line)
}

fn remove(path: &Path) -> io::Result<()> {
    match fs::remove_file(path) {
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        result => result,
    }
}

fn segment_age(path: &Path, now: SystemTime) -> io::Result<Option<Duration>> {
    let file = match fs::File::open(path) {
        Ok(file) => file,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(None),
        Err(error) => return Err(error),
    };
    let modified = file.metadata()?.modified()?;
    let mut first = String::new();
    BufReader::new(file).read_line(&mut first)?;
    let first = serde_json::from_str::<Value>(&first)
        .ok()
        .and_then(|entry| entry["wall_ms"].as_u64())
        .and_then(|stamp| UNIX_EPOCH.checked_add(Duration::from_millis(stamp)))
        .unwrap_or(modified);
    Ok(Some(now.duration_since(first).unwrap_or_default()))
}

fn trim_segment(path: &Path, limit: u64) -> io::Result<u64> {
    let size = length(path)?;
    if size <= limit {
        return Ok(size);
    }
    let mut input = BufReader::new(fs::File::open(path)?);
    input.seek(SeekFrom::End(-((limit + 1) as i64)))?;
    let mut tail = Vec::new();
    input.read_until(b'\n', &mut tail)?;
    tail.clear();
    input.read_to_end(&mut tail)?;
    drop(input);
    let temp = path.with_extension("trim.tmp");
    fs::write(&temp, &tail)?;
    fs::rename(temp, path)?;
    Ok(tail.len() as u64)
}

fn detailed_path(directory: &Path, user: u32) -> PathBuf {
    directory.join(format!("timeline-{user}-detail.jsonl"))
}

fn segment_paths(directory: &Path, user: u32, readings: bool) -> (PathBuf, PathBuf, u64) {
    let (suffix, limit) = if readings {
        ("-readings", READING_SEGMENT)
    } else {
        ("", EVENT_SEGMENT)
    };
    let active = directory.join(format!("timeline-{user}{suffix}.jsonl"));
    let previous = directory.join(format!("timeline-{user}{suffix}-previous.jsonl"));
    (active, previous, limit)
}

#[cfg(any(target_os = "android", test))]
pub(crate) fn export(
    directory: &Path,
    user: u32,
    detailed: bool,
    incident_at: u64,
    mut output: impl Write,
) -> io::Result<()> {
    if detailed {
        let file = match fs::File::open(detailed_path(directory, user)) {
            Ok(file) => Some(file),
            Err(error) if error.kind() == io::ErrorKind::NotFound => None,
            Err(error) => return Err(error),
        };
        if let Some(file) = file {
            let length = file.metadata()?.len();
            if !export_recording(BufReader::new(file.take(length)), &mut output, incident_at)? {
                return output.flush();
            }
        }
        output.write_all(b"=== Timeline complete ===\n")?;
        return output.flush();
    }
    let segments = [false, true].into_iter().flat_map(|readings| {
        let (active, previous, limit) = segment_paths(directory, user, readings);
        [(previous, limit), (active, limit)]
    });
    let now = SystemTime::now();
    for (path, limit) in segments {
        let file = match fs::File::open(path) {
            Ok(file) => file,
            Err(error) if error.kind() == io::ErrorKind::NotFound => continue,
            Err(error) => return Err(error),
        };
        if now
            .duration_since(file.metadata()?.modified()?)
            .is_ok_and(|age| age > DEFAULT_AGE)
        {
            continue;
        }
        io::copy(&mut file.take(limit), &mut output)?;
        output.write_all(b"\n")?;
    }
    output.write_all(b"=== Timeline complete ===\n")?;
    output.flush()
}

#[cfg(any(target_os = "android", test))]
fn export_recording(
    mut input: impl BufRead,
    mut output: impl Write,
    incident_at: u64,
) -> io::Result<bool> {
    use std::collections::{BTreeMap, BTreeSet};

    struct Scene {
        label: String,
        from: u64,
        to: u64,
        count: u32,
    }

    const MAX_LINE: u64 = 256 * 1024;
    let mut line = Vec::new();
    let mut first = true;
    let mut complete = true;
    let mut start_wall = 0;
    let mut start_boot = 0;
    let mut end_boot = 0;
    let mut content = String::new();
    let mut stop = None;
    let mut hardware_count = 0;
    let mut fps_count = 0;
    let mut metrics = BTreeSet::new();
    let mut sources = BTreeMap::<String, u32>::new();
    let mut scenes: Vec<Scene> = Vec::new();
    let mut previous_scene = None;
    let mut omitted_scenes = 0;
    let mut near_incident = 0;
    let mut costs = serde_json::Map::new();
    let mut track_cost = |key: &str, data: &Value| {
        let Some(us) = data["duration_us"].as_u64() else {
            return;
        };
        let row = costs
            .entry(key)
            .or_insert_with(|| json!({"count":0,"max_us":0,"total_us":0,"failures":0}));
        row["count"] = json!(row["count"].as_u64().unwrap_or_default() + 1);
        row["max_us"] = json!(row["max_us"].as_u64().unwrap_or_default().max(us));
        row["total_us"] = json!(
            row["total_us"]
                .as_u64()
                .unwrap_or_default()
                .saturating_add(us)
        );
        if data["failed"] == true {
            row["failures"] = json!(row["failures"].as_u64().unwrap_or_default() + 1);
        }
    };
    let incident_range = incident_at.saturating_sub(60_000)..=incident_at.saturating_add(30_000);
    while (&mut input)
        .take(MAX_LINE + 1)
        .read_until(b'\n', &mut line)?
        > 0
    {
        let terminated = line.ends_with(b"\n");
        if line.len() as u64 > MAX_LINE {
            if !terminated {
                input.skip_until(b'\n')?;
            }
            complete = false;
        } else if let Ok(entry) = serde_json::from_slice::<Value>(&line)
            && let Some(wall) = entry["wall_ms"].as_u64().filter(|&wall| wall > 0)
            && let Some(data) = entry.get("data").filter(|data| data.is_object())
        {
            let kind = entry["kind"].as_str().unwrap_or_default();
            let boot = entry["boot_ms"].as_u64().unwrap_or_default();
            if first {
                if kind != "recording_started" {
                    return Ok(false);
                }
                first = false;
                start_wall = wall;
                start_boot = data["started_ms"]
                    .as_u64()
                    .filter(|&stamp| stamp > 0)
                    .unwrap_or(boot);
                end_boot = start_boot;
                content = data["content"].as_str().unwrap_or_default().into();
            }
            output.write_all(&line)?;
            if !terminated {
                output.write_all(b"\n")?;
            }
            end_boot = end_boot.max(boot);
            if incident_at > 0 && incident_range.contains(&wall) {
                near_incident += 1;
            }
            match kind {
                "recording_stopped" => {
                    stop = Some(data["reason"].as_str().unwrap_or_default().to_owned())
                }
                "sampling" => {
                    if let Some(group) = data["group"].as_str() {
                        track_cost(group, data);
                    }
                }
                "layer_probe" => {
                    if let Some(queries) = data["queries"].as_array() {
                        for q in queries {
                            if let Some(op) = q["operation"].as_str() {
                                track_cost(op, q);
                            }
                        }
                    }
                }
                "readings" => {
                    hardware_count += 1;
                    if let Some(readings) = data["readings"].as_array() {
                        for reading in readings {
                            if reading["effective_quality"] == "VALID"
                                && let Some(metric) = reading["metric"]
                                    .as_str()
                                    .filter(|metric| !metric.trim().is_empty())
                            {
                                metrics.insert(metric.to_owned());
                            }
                        }
                    }
                }
                "fps_comparison" => {
                    fps_count += 1;
                    let task = &data["foreground"];
                    let mut label = task["activity"]
                        .as_str()
                        .filter(|value| !value.trim().is_empty())
                        .or_else(|| {
                            task["package"]
                                .as_str()
                                .filter(|value| !value.trim().is_empty())
                        })
                        .unwrap_or("前台任务未知")
                        .to_owned();
                    if let Some(id) = task["task"].as_u64().filter(|&id| id > 0) {
                        use std::fmt::Write as _;
                        let _ = write!(label, " #{id}");
                    }
                    let key = (
                        data["foreground_generation"].as_u64().unwrap_or_default(),
                        label,
                    );
                    let stamp = data["sample_boot_ms"]
                        .as_u64()
                        .filter(|&stamp| stamp > 0)
                        .unwrap_or(boot);
                    if previous_scene.as_ref() != Some(&key) {
                        if scenes.len() < 24 {
                            scenes.push(Scene {
                                label: key.1.clone(),
                                from: stamp,
                                to: stamp,
                                count: 1,
                            });
                        } else {
                            omitted_scenes += 1;
                        }
                        previous_scene = Some(key);
                    } else if omitted_scenes == 0
                        && let Some(scene) = scenes.last_mut()
                    {
                        scene.to = stamp;
                        scene.count += 1;
                    }
                    let displayed = &data["displayed"];
                    if displayed["quality"] == "VALID" {
                        let source =
                            normalize_fps_source(displayed["source"].as_str().unwrap_or_default());
                        *sources.entry(source.to_owned()).or_default() += 1;
                    }
                }
                _ => {}
            }
        } else {
            complete = false;
        }
        line.clear();
    }
    if !first {
        let seconds = |stamp: u64| stamp.saturating_sub(start_boot) / 1000;
        let scenes: Vec<_> = scenes.into_iter().map(|scene| json!({
            "label": scene.label, "from": seconds(scene.from), "to": seconds(scene.to), "count": scene.count,
        })).collect();
        writeln!(
            output,
            "@{}",
            json!({
                "started_wall_ms": start_wall, "seconds": seconds(end_boot), "content": content,
                "stop": stop, "costs":costs, "metrics": metrics, "sources": sources, "hardware_count": hardware_count,
                "fps_count": fps_count, "scenes": scenes, "omitted_scenes": omitted_scenes, "near_incident": near_incident,
            })
        )?;
    }
    Ok(complete)
}

fn write_command(
    directory: &Path,
    command: Command,
    recordings: &mut HashMap<u32, u64>,
) -> io::Result<()> {
    match command {
        Command::Start(user, started, line, ready) => {
            let target = detailed_path(directory, user);
            let temporary = target.with_extension("tmp");
            let result = fs::write(&temporary, line).and_then(|()| fs::rename(temporary, target));
            if result.is_ok() {
                recordings.insert(user, started);
            }
            let _ = ready.send(result);
            Ok(())
        }
        Command::Stop(user, started, line) => {
            if recordings.get(&user) != Some(&started) {
                return Ok(());
            }
            recordings.remove(&user);
            append(&detailed_path(directory, user), &line)
        }
        Command::Flush(ready) => {
            let _ = ready.send(());
            Ok(())
        }
        Command::Event(user, Some(started), _, line) => {
            if recordings.get(&user) != Some(&started) {
                return Ok(());
            }
            append(&detailed_path(directory, user), &line)
        }
        Command::Event(user, None, readings, line) => {
            let (active, previous, limit) = segment_paths(directory, user, readings);
            if line.len() as u64 > limit {
                return Err(io::Error::other("oversized timeline entry"));
            }
            let now = SystemTime::now();
            if segment_age(&previous, now)?.is_some_and(|age| age >= DEFAULT_AGE) {
                remove(&previous)?;
            } else {
                trim_segment(&previous, limit)?;
            }
            let active_age = segment_age(&active, now)?.unwrap_or_default();
            if active_age >= DEFAULT_AGE {
                remove(&active)?;
            } else if trim_segment(&active, limit)? + line.len() as u64 > limit
                || active_age >= ROTATION_AGE
            {
                remove(&previous)?;
                fs::rename(&active, &previous)?;
            }
            append(&active, &line)
        }
    }
}

pub(crate) fn reading(sample: &Sample, detailed: bool) -> Value {
    let mut result = json!({
        "metric": sample.metric_id, "value": sample.value, "unit": sample.unit,
        "quality": Quality::try_from(sample.quality).unwrap_or(Quality::Unavailable).as_str_name(),
        "sample_boot_ms": sample.boottime_ms,
        "source": if !detailed && sample.metric_id == "fps" {
            normalize_fps_source(&sample.source)
        } else { &sample.source },
        "usage": sample.has_usage,
        "frequency": sample.has_frequency,
        "minimum": sample.minimum, "maximum": sample.maximum,
    });
    if sample.metric_id != "fps" || detailed {
        result["detail"] = json!(sample.detail);
    }
    if detailed {
        result["values"] = json!(sample.values);
        if let Some(evidence) = &sample.fps_evidence {
            result["evidence"] = json!({
                "start_ms": evidence.window_start_boottime_ms,
                "end_ms": evidence.window_end_boottime_ms, "observed": evidence.observed_id,
                "frames": evidence.frame_count, "counter_before": evidence.counter_before,
                "counter_after": evidence.counter_after, "raw": evidence.raw,
            });
        }
    }
    result
}

fn normalize_fps_source(source: &str) -> &str {
    if source.starts_with("panel:") {
        return source;
    }
    source.split(':').next().unwrap_or(source)
}

pub(crate) fn comparison(point: &FpsCapturePoint) -> Value {
    let candidates: Vec<_> = point.candidates.iter().map(|candidate| {
        json!({"mode": candidate.mode, "reading": candidate.sample.as_ref().map(|s| reading(s, true))})
    }).collect();
    json!({
        "sample_boot_ms": point.boottime_ms, "foreground_generation": point.foreground_generation,
        "foreground": point.foreground.as_ref().map(|task| json!({
            "task": task.task_id, "package": task.package_name, "activity": task.activity,
            "display": task.display_id, "observed_ms": task.boottime_ms,
        })),
        "mode": point.mode, "attached": point.host_attached, "host_mode": point.host_mode,
        "monitor_requested": point.monitor_requested, "host_local_requested": point.host_local_fps_requested,
        "host_boot_ms": point.host_boottime_ms,
        "landscape": point.landscape, "candidates": candidates, "reason": point.selection_reason,
        "selected": point.selected.as_ref().map(|s| reading(s, true)),
        "displayed": point.displayed.as_ref().map(|s| reading(s, true)),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn export_streams_the_selected_users_segments_in_order() {
        let directory = std::env::temp_dir().join(format!("stari-export-{}", platform::session()));
        fs::create_dir(&directory).unwrap();
        let (events, previous, _) = segment_paths(&directory, 2, false);
        let (readings, _, _) = segment_paths(&directory, 2, true);
        fs::write(previous, b"old").unwrap();
        fs::write(events, b"new\n").unwrap();
        fs::write(readings, b"sample\n").unwrap();
        fs::write(segment_paths(&directory, 3, false).0, b"other user\n").unwrap();

        let mut output = Vec::new();
        export(&directory, 2, false, 0, &mut output).unwrap();
        assert_eq!(output, b"old\nnew\n\nsample\n\n=== Timeline complete ===\n");
        output.clear();
        export(&directory, 2, true, 0, &mut output).unwrap();
        assert_eq!(output, b"=== Timeline complete ===\n");
        fs::remove_dir_all(directory).unwrap();
    }

    #[test]
    fn detailed_export_preserves_old_entries_and_reports_summary() {
        let line = |wall, boot, kind, data| {
            json!({"wall_ms": wall, "boot_ms": boot, "kind": kind, "data": data}).to_string()
        };
        let records = [
            line(
                10_000,
                1000,
                "recording_started",
                json!({"started_ms": 1000}),
            ),
            line(
                12_000,
                3000,
                "readings",
                json!({"readings": [
                    {"metric": "battery_current", "effective_quality": "VALID"},
                    {"metric": "gpu", "effective_quality": "STALE"},
                ]}),
            ),
            line(
                13_000,
                4000,
                "fps_comparison",
                json!({
                    "foreground": {"task": 5, "package": "com.example.game"},
                    "displayed": {"source": "framework.task:5", "quality": "VALID"},
                }),
            ),
            line(
                14_000,
                5000,
                "recording_stopped",
                json!({"reason": "manual"}),
            ),
        ]
        .join("\n");
        let mut output = Vec::new();
        assert!(export_recording(records.as_bytes(), &mut output, 12_000).unwrap());
        let output = String::from_utf8(output).unwrap();
        let (raw, summary) = output.rsplit_once("\n@").unwrap();
        assert_eq!(raw, records);
        let summary: Value = serde_json::from_str(summary).unwrap();
        assert_eq!(summary["seconds"], 4);
        assert_eq!(summary["stop"], "manual");
        assert_eq!(summary["metrics"], json!(["battery_current"]));
        assert_eq!(summary["sources"]["framework.task"], 1);
        assert_eq!(summary["scenes"][0]["label"], "com.example.game #5");
        assert_eq!(summary["near_incident"], 4);
    }

    #[test]
    fn full_event_queue_keeps_recording_commands_in_order() {
        let (sender, receiver) = channel();
        let timeline = Timeline {
            sender: Some(sender),
            queued_events: Arc::new(AtomicUsize::new(0)),
            worker: None,
        };
        for _ in 0..=MAX_QUEUED_EVENTS {
            timeline.record(0, "readings", json!({}));
        }
        let _ready = timeline.start(
            0,
            100,
            360_100,
            stari_protocol::wire::CaptureContent::CaptureAll,
        );
        timeline.stop(0, 100, "manual");
        let _flushed = timeline.flush();

        let mut commands = receiver.try_iter();
        for _ in 0..MAX_QUEUED_EVENTS {
            assert!(matches!(commands.next(), Some(Command::Event(..))));
        }
        assert!(matches!(
            commands.next(),
            Some(Command::Start(0, 100, _, _))
        ));
        assert!(matches!(commands.next(), Some(Command::Stop(0, 100, _))));
        assert!(matches!(commands.next(), Some(Command::Flush(_))));
        assert!(commands.next().is_none());
    }

    #[test]
    fn mismatched_run_cannot_append_to_the_saved_recording() {
        let folder = std::env::temp_dir().join(format!("stari-timeline-{}", platform::session()));
        fs::create_dir(&folder).unwrap();
        {
            let timeline = Timeline::new(folder.clone());
            timeline
                .start(
                    0,
                    100,
                    360_100,
                    stari_protocol::wire::CaptureContent::CaptureAll,
                )
                .blocking_recv()
                .unwrap()
                .unwrap();
            timeline.detail(0, 200, "wrong_point", json!({}));
            timeline.detail(0, 100, "right_point", json!({}));
            timeline.stop(0, 200, "wrong_stop");
            timeline.stop(0, 100, "manual");
            timeline.detail(0, 100, "late_point", json!({}));
            timeline.flush().blocking_recv().unwrap();
            let recording = fs::read_to_string(folder.join("timeline-0-detail.jsonl")).unwrap();
            assert!(recording.contains("right_point") && recording.contains("manual"));
            assert!(!recording.contains("wrong") && !recording.contains("late_point"));
        }
        fs::remove_dir_all(folder).unwrap();
    }

    #[test]
    fn default_fps_history_removes_package_identity() {
        let sample = Sample {
            metric_id: "fps".into(),
            source: "framework.task:7:com.example.game".into(),
            ..Default::default()
        };
        assert_eq!(reading(&sample, false)["source"], "framework.task");
        assert_eq!(
            reading(&sample, true)["source"],
            "framework.task:7:com.example.game"
        );
    }
}
