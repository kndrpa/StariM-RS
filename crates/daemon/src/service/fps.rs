use super::{Shared, User};
use crate::{platform, timestats};
use stari_protocol::wire as w;
use std::{
    collections::HashMap,
    io,
    time::{Duration, Instant},
};

pub(super) fn task_identity(source: &str) -> Option<(u32, &str)> {
    let (id, package) = source.strip_prefix("framework.task:")?.split_once(':')?;
    let id = id.parse().ok()?;
    valid_package(package).then_some((id, package))
}

pub(super) fn valid_package(package: &str) -> bool {
    !package.is_empty()
        && package.len() <= 255
        && package
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'.' | b'_'))
}

pub(super) fn valid_fps_shape(sample: &w::Sample) -> bool {
    sample.metric_id == "fps"
        && sample.unit == "fps"
        && sample.value.is_finite()
        && (0.0..=1000.0).contains(&sample.value)
        && sample.source.len() <= 320
        && sample.detail.len() <= 4096
        && sample.text.len() <= 256
        && sample.values.len() <= 16
        && sample
            .fps_evidence
            .as_ref()
            .is_none_or(|evidence| evidence.observed_id.len() <= 512 && evidence.raw.len() <= 2048)
}

pub(super) fn valid_fps(sample: &w::Sample, now: u64) -> bool {
    // Unavailable/stale results carry the same target identity where known.
    valid_fps_shape(sample)
        && (sample.quality != w::Quality::Valid as i32
            || ((screen_fps_source(&sample.source) || task_identity(&sample.source).is_some())
                && sample.boottime_ms <= now
                && now.saturating_sub(sample.boottime_ms) <= 5000))
}

pub(super) fn capture_host_fps(
    sample: Option<w::Sample>,
    now: u64,
    prefix: &str,
) -> Option<w::Sample> {
    sample
        .filter(|sample| sample.source.starts_with(prefix) && sample.boottime_ms <= now)
        .map(|sample| checked_host_fps(sample, now))
}

pub(super) fn checked_host_fps(mut sample: w::Sample, now: u64) -> w::Sample {
    if valid_fps(&sample, now) {
        return sample;
    }
    if sample.quality == w::Quality::Valid as i32
        && sample.boottime_ms > 0
        && sample.boottime_ms <= now
        && now - sample.boottime_ms > 5000
        && valid_fps(&sample, sample.boottime_ms)
    {
        sample.quality = w::Quality::Stale as i32;
        sample.detail = "SystemUI FPS sample expired".into();
        return sample;
    }
    fps_status(
        "framework",
        w::Quality::Error,
        "Invalid SystemUI FPS sample",
        now,
    )
}

pub(super) fn sample_expired(sample: &w::Sample, interval_ms: u32, now: u64) -> bool {
    sample.boottime_ms == 0 || sample.boottime_ms > now || now > valid_through(sample, interval_ms)
}

pub(super) fn valid_through(sample: &w::Sample, interval_ms: u32) -> u64 {
    let limit = if sample.metric_id == "fps" {
        (u64::from(interval_ms) + 2_000).max(3_000)
    } else {
        (u64::from(interval_ms) * 3).max(5_000)
    };
    sample.boottime_ms.saturating_add(limit)
}

pub(super) fn host_fps(user: &User, now: u64) -> Option<w::Sample> {
    let (_, received, report) = user.host.as_ref()?;
    if received.elapsed() > Duration::from_secs(30) {
        return None;
    }
    let mut sample = report.fps.clone()?;
    if sample.source != "framework.task" && !sample.source.starts_with("framework.task:") {
        return None;
    }
    if sample.quality == w::Quality::Valid as i32 && sample_expired(&sample, 1_000, now) {
        sample.quality = w::Quality::Stale as i32;
        sample.detail = "Task FPS callback expired".into();
    }
    if sample.quality == w::Quality::Valid as i32
        && task_identity(&sample.source) != reported_task(report, now)
    {
        return None;
    }
    Some(sample)
}

#[derive(Clone, PartialEq, Eq)]
pub(super) struct Foreground {
    connection: u64,
    generation: u64,
    host_generation: u64,
    task: u32,
    pub(super) package: String,
    display_id: Option<i32>,
    activity: String,
}

impl Foreground {
    pub(super) fn same_task(&self, other: &Self) -> bool {
        self.connection == other.connection
            && self.task == other.task
            && self.package == other.package
            && self.display_id == other.display_id
    }
}

pub(super) fn foreground_task(user: &User, now: u64) -> Option<Foreground> {
    let (connection, _, report) = user.host.as_ref()?;
    foreground_from_report(*connection, user.foreground_generation, report, now)
}

pub(super) fn foreground_from_report(
    connection: u64,
    generation: u64,
    report: &w::HostReport,
    now: u64,
) -> Option<Foreground> {
    let task = fresh_foreground(report, now)?;
    Some(Foreground {
        connection,
        generation,
        host_generation: task.transition_generation,
        task: task.task_id,
        package: task.package_name.clone(),
        display_id: task.display_id,
        activity: task.activity.clone(),
    })
}

pub(super) fn reported_task(report: &w::HostReport, now: u64) -> Option<(u32, &str)> {
    let task = fresh_foreground(report, now)?;
    Some((task.task_id, task.package_name.as_str()))
}

fn fresh_foreground(report: &w::HostReport, now: u64) -> Option<&w::ForegroundTask> {
    let task = report.foreground.as_ref()?;
    let stamp = task.boottime_ms;
    (stamp > 0 && stamp <= now && now - stamp <= 6_000 && valid_package(&task.package_name))
        .then_some(task)
}

pub(super) fn screen_fps_source(source: &str) -> bool {
    matches!(source, "panel:framework.mode" | "panel:systemui.node")
}

pub(super) fn screen_fps(user: &User, now: u64) -> Option<w::Sample> {
    let sample = user.host.as_ref()?.2.fps.as_ref()?;
    (screen_fps_source(&sample.source)
        && sample.quality == w::Quality::Valid as i32
        && !sample_expired(sample, 1000, now))
    .then(|| sample.clone())
}

pub(super) fn fps_status(source: &str, quality: w::Quality, detail: &str, stamp: u64) -> w::Sample {
    w::Sample {
        metric_id: "fps".into(),
        unit: "fps".into(),
        source: source.into(),
        quality: quality as i32,
        detail: detail.into(),
        boottime_ms: stamp,
        ..Default::default()
    }
}

#[derive(Clone, PartialEq, Eq)]
enum LayerDemand {
    Monitor(String),
    Capture { generation: u64, detailed: bool },
}

#[derive(Clone)]
struct LayerTarget {
    user: u32,
    foreground: Foreground,
    demand: LayerDemand,
}

impl LayerTarget {
    fn same_sampling_context(&self, other: &Self) -> bool {
        self.user == other.user
            && self.foreground == other.foreground
            && self.demand == other.demand
    }

    fn needs_stats(&self, user: &User, now: u64) -> bool {
        // The selected sample is invalidated on source, lease and foreground changes.
        // Do not keep a second copy alive after any of those transitions.
        let automatic = matches!(&self.demand, LayerDemand::Monitor(mode) if mode.is_empty());
        !(automatic
            && user.samples.get("fps").is_some_and(|sample| {
                usable_fpsgo(sample)
                    && sample.text == self.foreground.package
                    && !sample_expired(sample, fps_interval_ms(user), now)
            }))
    }

    fn key(&self) -> (u32, bool) {
        (
            self.user,
            matches!(self.demand, LayerDemand::Capture { .. }),
        )
    }

    fn still_needed(&self, service: &super::Service, stamp: u64) -> bool {
        let user = &service.users[&self.user];
        if foreground_task(user, stamp).as_ref() != Some(&self.foreground) {
            return false;
        }
        match &self.demand {
            LayerDemand::Monitor(mode) => {
                *mode == user.config.fps_source
                    && uses_layers(user, stamp)
                    && service.fps_requested(self.user)
            }
            LayerDemand::Capture { generation, .. } => {
                user.capture.generation(stamp) == Some(*generation)
            }
        }
    }
}

const DETAILED_LAYER_INTERVAL_MS: u32 = 3_000;
const QUICK_LAYER_INTERVAL_MS: u32 = 1_000;
const MIN_LIVE_LAYER_INTERVAL_MS: u32 = 500;

fn next_layer_probe(period_ms: u32, last_probe: Option<Instant>) -> Option<Instant> {
    last_probe.map(|last| last + Duration::from_millis(u64::from(period_ms)))
}

pub(super) async fn sample_layers(shared: Shared) {
    if !cfg!(target_os = "android") {
        return;
    }
    let mut baselines = HashMap::<(u32, bool), (LayerTarget, timestats::Reader)>::new();
    let mut active_layers = HashMap::<u32, (Foreground, timestats::ActiveLayer)>::new();
    let mut stats_enabled = false;
    let mut retry_enable = Instant::now();
    let mut last_probe = None;
    let mut wakeup = shared.lock().await.sampler_wakeup.subscribe();
    loop {
        wakeup.borrow_and_update();
        let (targets, period_ms, task_fps_only, passive_users) = {
            let service = shared.lock().await;
            let now = platform::boottime_ms();
            let mut targets = Vec::new();
            let mut period_ms = DETAILED_LAYER_INTERVAL_MS;
            let mut task_fps_only = false;
            let mut passive_users = Vec::new();
            for (&id, user) in &service.users {
                let Some(foreground) = foreground_task(user, now) else {
                    continue;
                };
                let fps_requested = service.fps_requested(id);
                if user.capture.passive(now) {
                    passive_users.push(id);
                }
                if fps_requested && uses_layers(user, now) {
                    period_ms = period_ms.min(
                        fps_interval_ms(user)
                            .clamp(MIN_LIVE_LAYER_INTERVAL_MS, QUICK_LAYER_INTERVAL_MS),
                    );
                    targets.push(LayerTarget {
                        user: id,
                        foreground: foreground.clone(),
                        demand: LayerDemand::Monitor(user.config.fps_source.clone()),
                    });
                } else if fps_requested && user.config.fps_source.is_empty() {
                    task_fps_only = true;
                }
                if let Some(generation) = user.capture.generation(now) {
                    if !user.capture.is_detailed() {
                        period_ms = period_ms.min(QUICK_LAYER_INTERVAL_MS);
                    }
                    targets.push(LayerTarget {
                        user: id,
                        foreground,
                        demand: LayerDemand::Capture {
                            generation,
                            detailed: user.capture.is_detailed(),
                        },
                    });
                }
            }
            (targets, period_ms, task_fps_only, passive_users)
        };
        baselines.retain(|_, (previous, _)| {
            targets
                .iter()
                .any(|target| target.same_sampling_context(previous))
        });
        active_layers.retain(|id, (foreground, _)| {
            targets
                .iter()
                .any(|target| target.user == *id && target.foreground == *foreground)
        });
        if targets.is_empty() {
            last_probe = None;
            if task_fps_only {
                tokio::select! {
                    _ = tokio::time::sleep(Duration::from_millis(u64::from(QUICK_LAYER_INTERVAL_MS))) => {}
                    changed = wakeup.changed() => {
                        if changed.is_err() {
                            return;
                        }
                    }
                }
            } else if wakeup.changed().await.is_err() {
                return;
            }
            continue;
        }
        let now = Instant::now();
        if let Some(deadline) = next_layer_probe(period_ms, last_probe).filter(|&at| at > now) {
            tokio::select! {
                _ = tokio::time::sleep_until(deadline.into()) => {}
                changed = wakeup.changed() => {
                    if changed.is_err() {
                        return;
                    }
                }
            }
            continue;
        }
        last_probe = Some(now);
        // One list/latency probe per foreground, even during a concurrent capture.
        let Ok((probes, measured, targets)) = tokio::task::spawn_blocking(move || {
            let mut measured = HashMap::new();
            for target in &targets {
                measured.entry(target.user).or_insert_with(|| {
                    let mut costs = Vec::new();
                    let mut trace = String::new();
                    let rate = if target.foreground.display_id.is_none_or(|id| id == 0) {
                        let (_, probe) = active_layers.entry(target.user).or_insert_with(|| {
                            (target.foreground.clone(), timestats::ActiveLayer::default())
                        });
                        let recording = passive_users.contains(&target.user)
                            || targets.iter().any(|t| t.user == target.user && t.key().1);
                        probe.measure(
                            &target.foreground.package,
                            &target.foreground.activity,
                            &mut costs,
                            recording.then_some(&mut trace),
                        )
                    } else {
                        None
                    };
                    (rate, costs, trace)
                });
            }
            (active_layers, measured, targets)
        })
        .await
        else {
            active_layers = HashMap::new();
            continue;
        };
        active_layers = probes;
        let mut updates = Vec::with_capacity(targets.len());
        let mut fallback = Vec::new();
        {
            let mut service = shared.lock().await;
            let stamp = platform::boottime_ms();
            for target in targets {
                if !target.still_needed(&service, stamp) {
                    continue;
                }
                let (rate, _, trace) = &measured[&target.user];
                if let Some(rate) = rate {
                    baselines.remove(&target.key());
                    let mut sample = present_sample(rate);
                    sample.text.clone_from(&target.foreground.package);
                    if target.key().1
                        && let Some(evidence) = &mut sample.fps_evidence
                    {
                        append_latency_trace(evidence, trace);
                    }
                    updates.push((target, sample));
                } else if target.needs_stats(&service.users[&target.user], stamp) {
                    fallback.push(target);
                } else {
                    baselines.remove(&target.key());
                    // The latest probe missed. Do not let a cached latency sample mask FPSGO.
                    if let Some(user) = service.users.get_mut(&target.user) {
                        user.layer_fps = None;
                    }
                }
            }
        }
        let mut stats_costs = Vec::new();
        let try_enable = !stats_enabled && now >= retry_enable;
        let dump = if fallback.is_empty() {
            Err(io::Error::other("No TimeStats demand"))
        } else if stats_enabled || try_enable {
            let result = tokio::task::spawn_blocking(move || {
                let mut costs = Vec::new();
                let dump = timestats::read_layers(try_enable, &mut costs)
                    .map(|dump| (dump, platform::boottime_ms()));
                (dump, costs)
            })
            .await
            .map_err(io::Error::other)
            .and_then(|(dump, costs)| {
                stats_costs = costs;
                dump
            });
            stats_enabled = result.is_ok();
            if !stats_enabled {
                retry_enable = Instant::now() + Duration::from_secs(10);
            }
            if result.as_ref().is_err() || result.as_ref().is_ok_and(|(dump, _)| dump.restarted) {
                baselines.clear();
            }
            result
        } else {
            Err(io::Error::other("SurfaceFlinger TimeStats retry pending"))
        };
        let counters = dump
            .as_ref()
            .map(|(dump, stamp)| (timestats::LayerCounters::parse(&dump.text), *stamp));
        let error_stamp = platform::boottime_ms();
        for target in fallback {
            let key = target.key();
            let sample = match &counters {
                Ok((counters, stamp)) => {
                    let (_, reader) = baselines.entry(key).or_insert_with(|| {
                        let reader =
                            if matches!(target.demand, LayerDemand::Capture { detailed: true, .. })
                            {
                                timestats::Reader::with_max_window(
                                    u64::from(DETAILED_LAYER_INTERVAL_MS) + 2_000,
                                )
                            } else {
                                timestats::Reader::default()
                            };
                        (target.clone(), reader)
                    });
                    let mut evidence = String::new();
                    let reading = reader.update_target(
                        counters,
                        &target.foreground.package,
                        &target.foreground.activity,
                        *stamp,
                        key.1.then_some(&mut evidence),
                    );
                    layer_reading(reading, *stamp, evidence)
                }
                Err(error) => fps_status(
                    "surfaceflinger.timestats",
                    w::Quality::Error,
                    &error.to_string(),
                    error_stamp,
                ),
            };
            let mut sample = sample;
            sample.text = target.foreground.package.clone();
            if target.key().1 {
                let evidence = sample.fps_evidence.get_or_insert_with(|| w::FpsEvidence {
                    window_end_boottime_ms: sample.boottime_ms,
                    ..Default::default()
                });
                append_latency_trace(evidence, &measured[&target.user].2);
            }
            updates.push((target, sample));
        }
        let mut service = shared.lock().await;
        let now = platform::boottime_ms();
        for (id, (rate, mut costs, trace)) in measured {
            let used_stats = updates
                .iter()
                .any(|(t, s)| t.user == id && s.source == "surfaceflinger.timestats");
            if used_stats {
                costs.extend_from_slice(&stats_costs);
            }
            let Some(user) = service.users.get_mut(&id) else {
                continue;
            };
            for &cost in &costs {
                user.timeline.costs.add(cost);
            }
            if user.capture.is_detailed()
                && (user.capture.passive(now) || user.capture.generation(now).is_some())
            {
                let started = user.capture.started();
                let data = serde_json::json!({
                    "latency_hit":rate.is_some(), "timestats_requested":used_stats,
                    "latency_trace":trace.trim(), "list_called":costs.iter().any(|c|c.name=="list"),
                    "queries": costs.iter().filter(|c| c.start_ms>=started).map(|c| serde_json::json!({
                        "operation":c.name, "start_ms":c.start_ms, "duration_us":c.elapsed_us, "failed":c.failed
                    })).collect::<Vec<_>>()
                });
                service.timeline.detail(id, started, "layer_probe", data);
            }
        }
        for (target, sample) in updates {
            if !target.still_needed(&service, now) {
                baselines.remove(&target.key());
                continue;
            }
            let user = service.users.get_mut(&target.user).unwrap();
            match target.demand {
                LayerDemand::Monitor(_) => user.layer_fps = Some((target.foreground, sample)),
                LayerDemand::Capture { generation, .. } => {
                    user.capture_layer_fps = Some((generation, target.foreground, sample))
                }
            }
        }
    }
}

fn append_latency_trace(evidence: &mut w::FpsEvidence, trace: &str) {
    // Reserve space for the fallback even when TimeStats matched several layers.
    let old_limit = evidence.raw.len().min(1100);
    let trace_limit = trace.len().min(900);
    if trace_limit > 0 {
        evidence
            .raw
            .truncate(evidence.raw.floor_char_boundary(old_limit));
        if !evidence.raw.is_empty() && !evidence.raw.ends_with('\n') {
            evidence.raw.push('\n');
        }
        evidence
            .raw
            .push_str(&trace[..trace.floor_char_boundary(trace_limit)]);
    }
}

fn present_sample(rate: &timestats::PresentRate) -> w::Sample {
    let detail = if rate.frames == 0 {
        "No new presents between two readings of the foreground window"
    } else {
        "Foreground layer presentation timestamps from SurfaceFlinger"
    };
    let mut sample = fps_status(
        "surfaceflinger.latency",
        w::Quality::Valid,
        detail,
        rate.end_ms,
    );
    sample.value = rate.rate;
    sample.fps_evidence = Some(w::FpsEvidence {
        window_start_boottime_ms: rate.start_ms,
        window_end_boottime_ms: rate.end_ms,
        observed_id: rate.layer.clone(),
        frame_count: Some(rate.frames),
        ..Default::default()
    });
    sample
}

fn layer_reading(reading: timestats::Reading, stamp: u64, raw: String) -> w::Sample {
    let (quality, detail) = match &reading {
        timestats::Reading::Missing => (
            w::Quality::Unavailable,
            "No matching foreground layers in SurfaceFlinger TimeStats (up to 128 layers)",
        ),
        timestats::Reading::Warming(reason) => (w::Quality::WarmingUp, *reason),
        timestats::Reading::Rate(_) => (
            w::Quality::Valid,
            "Foreground layer presentation rate from SurfaceFlinger TimeStats",
        ),
    };
    let mut sample = fps_status("surfaceflinger.timestats", quality, detail, stamp);
    if let timestats::Reading::Rate(rate) = reading {
        sample.value = rate.rate;
        sample.fps_evidence = Some(w::FpsEvidence {
            window_start_boottime_ms: rate.start_ms,
            window_end_boottime_ms: stamp,
            observed_id: rate.layer,
            frame_count: Some(rate.after - rate.before),
            counter_before: Some(rate.before),
            counter_after: Some(rate.after),
            raw,
        });
    } else if !raw.is_empty() {
        sample.fps_evidence = Some(w::FpsEvidence {
            window_end_boottime_ms: stamp,
            raw,
            ..Default::default()
        });
    }
    sample
}

pub(super) fn prefer_task_fps(root: &w::Sample, task: Option<w::Sample>) -> w::Sample {
    match task {
        Some(sample) if sample.quality == w::Quality::Valid as i32 => sample,
        Some(sample) if root.quality != w::Quality::Valid as i32 => sample,
        _ => root.clone(),
    }
}

pub(super) fn usable_fpsgo(sample: &w::Sample) -> bool {
    sample.source.starts_with("mtk.fpsgo:") && sample.quality == w::Quality::Valid as i32
}

pub(super) fn automatic_fps(
    layer: &w::Sample,
    task: Option<w::Sample>,
    fpsgo: &w::Sample,
) -> w::Sample {
    if let Some(sample) = task
        .as_ref()
        .filter(|sample| sample.quality == w::Quality::Valid as i32)
    {
        return sample.clone();
    }
    if layer.source != "surfaceflinger.latency" && usable_fpsgo(fpsgo) {
        return fpsgo.clone();
    }
    if layer.quality == w::Quality::Valid as i32 {
        return layer.clone();
    }
    match task {
        Some(sample) if fpsgo.quality != w::Quality::Valid as i32 => sample,
        _ => fpsgo.clone(),
    }
}

fn uses_layers(user: &User, now: u64) -> bool {
    should_probe_layers(
        &user.config.fps_source,
        host_fps(user, now).is_some_and(|sample| sample.quality == w::Quality::Valid as i32),
    )
}

fn should_probe_layers(fps_source: &str, task_fps_valid: bool) -> bool {
    fps_source == "timestats" || (fps_source.is_empty() && !task_fps_valid)
}

pub(super) fn fps_interval_ms(user: &User) -> u32 {
    user.config
        .items
        .iter()
        .find(|item| item.id == "fps")
        .map_or(stari_core::DEFAULT_INTERVAL_MS, |item| item.interval_ms)
}

pub(super) fn layer_fps(current: &User, foreground: Option<&Foreground>, stamp: u64) -> w::Sample {
    current
        .layer_fps
        .as_ref()
        .filter(|(target, _)| Some(target) == foreground)
        .map(|(_, sample)| active_reading(sample, 1_000, stamp))
        .unwrap_or_else(|| missing_layer_fps(foreground, stamp))
}

fn missing_layer_fps(foreground: Option<&Foreground>, stamp: u64) -> w::Sample {
    let (quality, detail) = if foreground.is_some() {
        (
            w::Quality::WarmingUp,
            "Waiting for SurfaceFlinger TimeStats",
        )
    } else {
        (w::Quality::Unavailable, "No foreground task from SystemUI")
    };
    fps_status("surfaceflinger.timestats", quality, detail, stamp)
}

fn active_reading(sample: &w::Sample, interval_ms: u32, stamp: u64) -> w::Sample {
    let mut sample = sample.clone();
    if sample.quality == w::Quality::Valid as i32 && sample_expired(&sample, interval_ms, stamp) {
        sample.quality = w::Quality::Stale as i32;
    }
    sample
}

pub(super) struct FpsKernelCandidates {
    pub(super) fpsgo: w::Sample,
    pub(super) panel: w::Sample,
}

pub(super) fn capture_point(
    current: &User,
    foreground: Option<&Foreground>,
    sampled_for: Option<&Foreground>,
    readings: FpsKernelCandidates,
    monitor_requested: bool,
    stamp: u64,
) -> w::FpsCapturePoint {
    let started = current.capture.started();
    let host = current.host.as_ref().map(|(_, _, report)| report);
    let reported_foreground = host
        .filter(|report| reported_task(report, stamp).is_some())
        .and_then(|report| report.foreground.clone());
    let host = host.filter(|report| report.boottime_ms >= started);
    let period = fps_interval_ms(current);
    let selected = monitor_requested
        .then(|| current.samples.get("fps"))
        .flatten()
        .map(|sample| active_reading(sample, period, stamp));
    let mode = match current.config.fps_source.as_str() {
        "" => "auto",
        mode => mode,
    };
    let selection_reason = match &selected {
        Some(sample) if sample.quality == w::Quality::Valid as i32 && mode == "auto" => {
            format!(
                "First valid foreground source in automatic order: {}",
                sample.source
            )
        }
        Some(sample) if sample.quality == w::Quality::Valid as i32 => {
            format!("Configured mode {mode} uses {}", sample.source)
        }
        Some(sample) if sample.quality == w::Quality::Stale as i32 => {
            format!("Selected {} sample expired", sample.source)
        }
        Some(sample) => sample.detail.clone(),
        None if monitor_requested => "Monitor requested FPS, waiting for telemetry".into(),
        None => "No monitor FPS demand; diagnostic samples only".into(),
    };
    let unexpected_foreground = || {
        fps_status(
            "mtk.fpsgo",
            w::Quality::WarmingUp,
            "Foreground app changed during sampling",
            stamp,
        )
    };
    let task = host
        .and_then(|report| report.capture_task_fps.as_ref())
        .filter(|sample| sample.boottime_ms >= started)
        .filter(|sample| {
            sample.quality != w::Quality::Valid as i32 || {
                foreground.is_some_and(|target| {
                    task_identity(&sample.source) == Some((target.task, target.package.as_str()))
                })
            }
        })
        .map(|sample| active_reading(sample, 1_000, stamp))
        .unwrap_or_else(|| {
            fps_status(
                "framework.task",
                w::Quality::Unavailable,
                "No SystemUI task sample for the current foreground",
                stamp,
            )
        });
    let screen = host
        .and_then(|report| report.capture_screen_fps.as_ref())
        .filter(|sample| sample.boottime_ms >= started)
        .map(|sample| active_reading(sample, 1_000, stamp))
        .unwrap_or_else(|| {
            fps_status(
                "panel:systemui.node",
                w::Quality::Unavailable,
                "No SystemUI screen sample in this capture",
                stamp,
            )
        });
    let candidate = |mode: &str, sample| w::FpsCandidate {
        mode: mode.into(),
        sample: Some(sample),
    };
    w::FpsCapturePoint {
        boottime_ms: stamp,
        foreground: reported_foreground,
        mode: mode.into(),
        monitor_requested,
        host_attached: host.is_some_and(|report| report.attached),
        host_mode: host.map(|report| report.mode.clone()).unwrap_or_default(),
        landscape: host.and_then(|report| report.landscape),
        candidates: vec![
            candidate("task", task),
            candidate(
                "timestats",
                current
                    .capture_layer_fps
                    .as_ref()
                    .filter(|(generation, target, sample)| {
                        current.capture.generation(stamp) == Some(*generation)
                            && Some(target) == foreground
                            && sample.boottime_ms >= started
                    })
                    .map(|(_, _, sample)| {
                        let interval = if current.capture.is_detailed() {
                            DETAILED_LAYER_INTERVAL_MS
                        } else {
                            1_000
                        };
                        active_reading(sample, interval, stamp)
                    })
                    .unwrap_or_else(|| missing_layer_fps(foreground, stamp)),
            ),
            candidate(
                "fpsgo",
                if foreground == sampled_for {
                    readings.fpsgo
                } else {
                    unexpected_foreground()
                },
            ),
            candidate("panel_root", readings.panel),
            candidate("panel_systemui", screen),
        ],
        selected,
        selection_reason,
        displayed: host.and_then(|report| report.capture_display_fps.clone()),
        host_local_fps_requested: host.is_some_and(|report| report.local_fps_requested),
        host_boottime_ms: host.map_or(0, |report| report.boottime_ms),
        foreground_generation: current.foreground_generation,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn automatic_selection_prefers_task_then_layer_then_fpsgo() {
        let sample = |source: &str, quality: w::Quality, value: f64| w::Sample {
            metric_id: "fps".into(),
            unit: "fps".into(),
            source: source.into(),
            quality: quality as i32,
            value,
            ..Default::default()
        };
        let layer = sample("surfaceflinger.latency", w::Quality::Valid, 58.0);
        let task = sample(
            "framework.task:42:com.example.game",
            w::Quality::Valid,
            59.5,
        );
        let fpsgo = sample(
            "mtk.fpsgo:/sys/kernel/fpsgo/status",
            w::Quality::Valid,
            120.0,
        );

        let selected = automatic_fps(&layer, Some(task.clone()), &fpsgo);
        assert_eq!(selected.source, task.source);
        assert_eq!(selected.value, 59.5);

        let stats = sample("surfaceflinger.timestats", w::Quality::Valid, 30.0);
        assert_eq!(automatic_fps(&stats, None, &fpsgo).source, fpsgo.source);
        let zero = sample("framework.task:42:com.example.game", w::Quality::Valid, 0.0);
        assert_eq!(automatic_fps(&layer, Some(zero), &fpsgo).value, 0.0);
        let warming_layer = sample("surfaceflinger.timestats", w::Quality::WarmingUp, 0.0);
        let stale_task = sample("framework.task", w::Quality::Stale, 0.0);
        let selected = automatic_fps(&layer, Some(stale_task), &fpsgo);
        assert_eq!(selected.source, layer.source);
        assert_eq!(selected.value, 58.0);

        let unavailable_task = sample("framework.task", w::Quality::Unavailable, 0.0);
        let selected = automatic_fps(&warming_layer, Some(unavailable_task), &fpsgo);
        assert_eq!(selected.source, fpsgo.source);
    }

    #[test]
    fn automatic_mode_probes_layers_only_when_task_fps_is_unavailable() {
        assert!(should_probe_layers("timestats", true));
        assert!(should_probe_layers("", false));
        assert!(!should_probe_layers("", true));
        assert!(!should_probe_layers("task", false));
    }

    #[test]
    fn layer_polling_respects_live_and_capture_rates() {
        let first = Instant::now();
        assert_eq!(next_layer_probe(DETAILED_LAYER_INTERVAL_MS, None), None);
        for period in [
            MIN_LIVE_LAYER_INTERVAL_MS,
            750,
            QUICK_LAYER_INTERVAL_MS,
            DETAILED_LAYER_INTERVAL_MS,
        ] {
            assert_eq!(
                next_layer_probe(period, Some(first)),
                Some(first + Duration::from_millis(u64::from(period)))
            );
        }
    }
}
