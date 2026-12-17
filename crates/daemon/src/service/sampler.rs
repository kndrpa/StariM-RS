use super::{Peer, Service, Shared, TimelineState, User, fps::*, sample_expired};
use crate::{platform, timeline};
use serde_json::json;
use stari_protocol::wire as w;
use std::{
    collections::{BTreeMap, HashMap},
    time::{Duration, Instant},
};
use tokio::sync::{mpsc, oneshot};

const STABLE_SUMMARY_MS: u64 = 30_000;
const CHANGED_SUMMARY_MS: u64 = 15_000;
const CHANGED_WINDOW_MS: u64 = 60_000;
const CAPTURE_CLOCK_CHECK_MS: u64 = 2_000;

impl TimelineState {
    fn reading_changed(&mut self, now: u64) {
        self.frequent_summaries_until = now + CHANGED_WINDOW_MS;
        self.next_summary = self.next_summary.min(now + CHANGED_SUMMARY_MS);
    }

    fn summary_due(&mut self, now: u64) -> bool {
        if now < self.next_summary {
            return false;
        }
        let interval = if now < self.frequent_summaries_until {
            CHANGED_SUMMARY_MS
        } else {
            STABLE_SUMMARY_MS
        };
        self.next_summary = now + interval;
        true
    }
}

pub struct Job {
    pub(super) user: u32,
    pub(super) revision: u64,
    pub(super) ids: Vec<String>,
    pub(super) inputs: SamplingInputs,
    pub(super) foreground: Option<Foreground>,
    pub(super) capture_generation: Option<u64>,
    detail_started: Option<u64>,
    delay_ms: u64,
    skip_fpsgo: bool,
}
pub struct Finished {
    pub(super) timing: Option<(crate::timing::Cost, u64)>,
    pub(super) user: u32,
    pub(super) inputs: SamplingInputs,
    pub(super) samples: Vec<w::Sample>,
    pub(super) foreground: Option<Foreground>,
    pub(super) capture: Option<(u64, FpsKernelCandidates)>,
    pub(super) detail_started: Option<u64>,
}

pub(super) struct SamplingInputs {
    gpu_profile: String,
    power_multiplier: f64,
    battery_current_milliamps: Option<bool>,
    fps_source: String,
}

impl From<&w::Configuration> for SamplingInputs {
    fn from(config: &w::Configuration) -> Self {
        Self {
            gpu_profile: config.gpu_profile.clone(),
            power_multiplier: config.power_multiplier,
            battery_current_milliamps: config.battery_current_milliamps,
            fps_source: config.fps_source.clone(),
        }
    }
}

impl SamplingInputs {
    fn matches(&self, metric: &str, config: &w::Configuration) -> bool {
        match metric {
            "gpu" => self.gpu_profile == config.gpu_profile,
            "battery_power" => {
                self.power_multiplier == config.power_multiplier
                    && self.battery_current_milliamps == config.battery_current_milliamps
            }
            "battery_current" => self.battery_current_milliamps == config.battery_current_milliamps,
            "fps" => self.fps_source == config.fps_source,
            _ => true,
        }
    }
}

type Worker = std::sync::mpsc::SyncSender<Job>;
type WorkerStart = (Worker, mpsc::Receiver<Finished>);

#[derive(Clone, Copy)]
enum Lane {
    Basic,
    Hardware,
    Fps,
}

impl Lane {
    fn accepts(self, id: &str) -> bool {
        match self {
            Self::Basic => matches!(id, "ram" | "swap" | "network"),
            Self::Fps => id == "fps",
            Self::Hardware => !matches!(id, "ram" | "swap" | "network" | "fps"),
        }
    }

    fn collector(self) -> stari_core::Collector {
        use stari_core::ReaderGroup;
        stari_core::Collector::for_group(match self {
            Self::Basic => ReaderGroup::Basic,
            Self::Hardware => ReaderGroup::Hardware,
            Self::Fps => ReaderGroup::Fps,
        })
    }
}

fn worker(lane: Lane) -> WorkerStart {
    let (jobs, input) = std::sync::mpsc::sync_channel::<Job>(1);
    let (output, results) = mpsc::channel(1);
    std::thread::Builder::new()
        .name("stari-sampler".into())
        .spawn(move || {
            let mut collectors = HashMap::new();
            while let Ok(mut job) = input.recv() {
                let collector = collectors
                    .entry(job.user)
                    .or_insert_with(|| lane.collector());
                let foreground = job
                    .foreground
                    .as_ref()
                    .map(|target| target.package.as_str());
                let start = Instant::now();
                let start_ms = platform::boottime_ms();
                let capture = job.capture_generation.map(|generation| {
                    let (fpsgo, panel) = collector.capture_fps(foreground);
                    (generation, FpsKernelCandidates { fpsgo, panel })
                });
                let shared_fps = capture
                    .as_ref()
                    .filter(|_| job.ids.iter().any(|id| id == "fps"))
                    .and_then(|(_, candidates)| match job.inputs.fps_source.as_str() {
                        "" | "fpsgo" => Some(candidates.fpsgo.clone()),
                        "panel" => Some(candidates.panel.clone()),
                        _ => None,
                    });
                if shared_fps.is_some() {
                    job.ids.retain(|id| id != "fps");
                }
                let mut samples = collector.sample(
                    &job.ids,
                    &job.inputs.gpu_profile,
                    job.inputs.power_multiplier,
                    job.inputs.battery_current_milliamps,
                    if job.skip_fpsgo {
                        "task"
                    } else {
                        &job.inputs.fps_source
                    },
                    foreground,
                );
                samples.extend(shared_fps);
                if output
                    .blocking_send(Finished {
                        timing: Some((
                            crate::timing::Cost {
                                name: match lane {
                                    Lane::Basic => "basic",
                                    Lane::Hardware => "hardware",
                                    Lane::Fps => "fps",
                                },
                                start_ms,
                                elapsed_us: start.elapsed().as_micros() as u64,
                                failed: false,
                            },
                            job.delay_ms,
                        )),
                        user: job.user,
                        inputs: job.inputs,
                        samples,
                        foreground: job.foreground,
                        capture,
                        detail_started: job.detail_started,
                    })
                    .is_err()
                {
                    break;
                }
            }
        })
        .expect("sampling thread");
    (jobs, results)
}

pub async fn start_sampler(shared: Shared) {
    let (out, ready) = oneshot::channel();
    let _ = std::thread::Builder::new()
        .name("stari-capabilities".into())
        .spawn(move || {
            let _ = out.send(stari_core::Collector::new().capabilities());
        });
    for lane in [Lane::Basic, Lane::Hardware, Lane::Fps] {
        let (worker, results) = worker(lane);
        tokio::spawn(schedule_lane(shared.clone(), worker, results, Some(lane)));
    }
    tokio::spawn(sample_layers(shared.clone()));
    if let Ok(capabilities) = ready.await {
        let mut service = shared.lock().await;
        service.capabilities = capabilities;
        let users: Vec<_> = service.users.keys().copied().collect();
        for user in users {
            service.broadcast_state(user);
        }
    }
}

#[cfg(test)]
pub(super) fn due_jobs(service: &Service, now: Instant) -> Vec<Job> {
    due_for_lane(service, now, platform::boottime_ms(), None).0
}

fn due_for_lane(
    service: &Service,
    now: Instant,
    stamp: u64,
    lane: Option<Lane>,
) -> (Vec<Job>, Option<Instant>) {
    let mut aggregate = BTreeMap::<(u32, &str), u32>::new();
    for peer in service.peers.values().filter(|p| p.lease > now) {
        for demand in &peer.demands {
            if matches!(demand.metric_id.as_str(), "time" | "date")
                || lane.is_some_and(|lane| !lane.accepts(&demand.metric_id))
            {
                continue;
            }
            aggregate
                .entry((peer.user, &demand.metric_id))
                .and_modify(|period| *period = (*period).min(demand.interval_ms))
                .or_insert(demand.interval_ms);
        }
    }
    for (&user, current) in &service.users {
        if detailed_run(current, stamp).is_none() {
            continue;
        }
        for &id in stari_core::metric_ids() {
            if diagnostic_metric(id) && lane.is_none_or(|lane| lane.accepts(id)) {
                aggregate
                    .entry((user, id))
                    .and_modify(|period| *period = (*period).min(2_000))
                    .or_insert(2_000);
            }
        }
    }
    let mut next = None;
    let mut groups = BTreeMap::<u32, (Vec<String>, Option<u64>)>::new();
    for ((user, metric), period) in aggregate {
        let deadline = sample_deadline(&service.users[&user], metric, period, now);
        if deadline <= now {
            groups.entry(user).or_default().0.push(metric.to_owned());
        } else {
            keep_earliest(&mut next, deadline);
        }
    }
    let capture_lane = lane.is_none() || matches!(lane, Some(Lane::Fps));
    if capture_lane {
        for (&user, current) in &service.users {
            if let Some(generation) = current.capture.due(stamp) {
                groups.entry(user).or_default().1 = Some(generation);
            } else if let Some(next_sample) = current.capture.next_sample_at(stamp) {
                keep_earliest(&mut next, now + Duration::from_millis(next_sample - stamp));
            }
        }
    }
    let jobs = groups
        .into_iter()
        .map(|(user, (ids, capture_generation))| {
            let current = &service.users[&user];
            Job {
                user,
                revision: current.revision,
                ids,
                inputs: (&current.config).into(),
                foreground: None,
                capture_generation,
                detail_started: detailed_run(current, stamp),
                delay_ms: 0,
                skip_fpsgo: false,
            }
        })
        .collect();
    (jobs, next)
}

fn keep_earliest(next: &mut Option<Instant>, deadline: Instant) {
    *next = Some(next.map_or(deadline, |current| current.min(deadline)));
}

fn diagnostic_metric(id: &str) -> bool {
    !matches!(id, "time" | "date" | "fps")
}

fn detailed_run(user: &User, now: u64) -> Option<u64> {
    user.capture
        .records_hardware(now)
        .then(|| user.capture.started())
}

fn sample_deadline(user: &User, metric: &str, period_ms: u32, now: Instant) -> Instant {
    user.last_sampled.get(metric).map_or(now, |last| {
        *last + Duration::from_millis(u64::from(period_ms))
    })
}

fn demanded_period<'a>(
    peers: impl Iterator<Item = &'a Peer>,
    user: u32,
    metric: &str,
    now: Instant,
) -> Option<u32> {
    peers
        .filter(|peer| peer.user == user && peer.lease > now)
        .flat_map(|peer| &peer.demands)
        .filter(|demand| demand.metric_id == metric)
        .map(|demand| demand.interval_ms)
        .min()
}

pub(super) fn dispatch(service: &mut Service, worker: &Worker, pending: &mut Vec<Job>) -> bool {
    let now = Instant::now();
    let stamp = platform::boottime_ms();
    while let Some(mut job) = pending.pop() {
        let current = &service.users[&job.user];
        if job.revision != current.revision {
            continue;
        }
        job.detail_started = job
            .detail_started
            .filter(|&id| detailed_run(current, stamp) == Some(id));
        job.ids.retain(|id| {
            let period = demanded_period(service.peers.values(), job.user, id, now);
            let period = if job.detail_started.is_some() && diagnostic_metric(id) {
                Some(period.unwrap_or(2_000).min(2_000))
            } else {
                period
            };
            period.is_some_and(|period| {
                let deadline = sample_deadline(current, id, period, now);
                job.delay_ms = job
                    .delay_ms
                    .max(now.saturating_duration_since(deadline).as_millis() as u64);
                deadline <= now
            })
        });
        job.capture_generation = job
            .capture_generation
            .filter(|&generation| current.capture.due(stamp) == Some(generation));
        if job.ids.is_empty() && job.capture_generation.is_none() {
            continue;
        }
        if job.capture_generation.is_some() || job.ids.iter().any(|id| id == "fps") {
            job.foreground = foreground_task(current, stamp);
            job.skip_fpsgo = job.capture_generation.is_none()
                && job.inputs.fps_source.is_empty()
                && (host_fps(current, stamp)
                    .is_some_and(|s| s.quality == w::Quality::Valid as i32)
                    || current.layer_fps.as_ref().is_some_and(|(target, s)| {
                        Some(target) == job.foreground.as_ref()
                            && s.source == "surfaceflinger.latency"
                            && s.quality == w::Quality::Valid as i32
                            && !sample_expired(s, 1000, stamp)
                    }));
        }
        let user = job.user;
        let scheduled = job.ids.clone();
        let capture = job.capture_generation;
        if worker.try_send(job).is_ok() {
            let current = service.users.get_mut(&user).unwrap();
            for id in scheduled {
                current.last_sampled.insert(id, now);
            }
            if let Some(generation) = capture {
                current.capture.queued(generation, stamp);
            }
            return true;
        }
        break;
    }
    false
}

pub(super) fn publish_samples(service: &mut Service, mut result: Finished, now: Instant) {
    let fresh_demand = service.fps_requested_at(result.user, now);
    let Some(current) = service.users.get_mut(&result.user) else {
        return;
    };
    let stamp = platform::boottime_ms();
    let detailed = detailed_run(current, stamp).is_some_and(|id| result.detail_started == Some(id));
    let passive = current.capture.passive(stamp);
    if let Some((cost, delay_ms)) = result.timing {
        current.timeline.costs.add(cost);
        if (passive
            || (current.capture.is_detailed()
                && current.capture.active(stamp)
                && if cost.name == "fps" {
                    current.capture.generation(stamp).is_some()
                } else {
                    detailed
                }))
            && cost.start_ms >= current.capture.started()
        {
            service.timeline.detail(result.user, current.capture.started(), "sampling", json!({
                "group":cost.name, "start_ms":cost.start_ms, "duration_us":cost.elapsed_us,
                "delay_ms":delay_ms, "publish_ms":stamp,
                "metrics":result.samples.iter().map(|s|s.metric_id.as_str()).collect::<Vec<_>>(),
            }));
        }
    }
    let mut sampled_hardware = false;
    result.samples.retain(|sample| {
        if !result.inputs.matches(&sample.metric_id, &current.config) {
            return false;
        }
        let diagnostic_sample = detailed && diagnostic_metric(&sample.metric_id);
        sampled_hardware |= diagnostic_sample;
        let still_requested = service.peers.values().any(|peer| {
            peer.user == result.user
                && peer.lease > now
                && peer.demands.iter().any(|d| d.metric_id == sample.metric_id)
        });
        if !still_requested {
            if diagnostic_sample {
                current
                    .timeline
                    .diagnostic_samples
                    .insert(sample.metric_id.clone(), sample.clone());
            } else {
                current.last_sampled.remove(&sample.metric_id);
            }
        }
        still_requested
    });
    for sample in &mut result.samples {
        current
            .timeline
            .diagnostic_samples
            .remove(&sample.metric_id);
        if sample.metric_id == "fps" {
            let stamp = platform::boottime_ms();
            let foreground = foreground_task(current, stamp);
            if sample.source.starts_with("mtk.fpsgo:") && foreground != result.foreground {
                *sample = fps_status(
                    "mtk.fpsgo",
                    w::Quality::WarmingUp,
                    "Foreground app changed",
                    stamp,
                );
            }
            match current.config.fps_source.as_str() {
                "task" => {
                    *sample = prefer_task_fps(sample, host_fps(current, stamp));
                }
                "panel" => {
                    if let Some(screen) = screen_fps(current, stamp)
                        && (sample.quality != w::Quality::Valid as i32
                            || screen.source == "panel:systemui.node")
                    {
                        *sample = screen;
                    }
                }
                "" => {
                    let layer = layer_fps(current, foreground.as_ref(), stamp);
                    *sample = automatic_fps(&layer, host_fps(current, stamp), sample);
                }
                "timestats" => {
                    *sample = layer_fps(current, foreground.as_ref(), stamp);
                }
                _ => {}
            }
        }
        let stamp = platform::boottime_ms();
        let previous = current.timeline.quality.get(&sample.metric_id);
        let transition = previous.is_none_or(|(source, quality, at)| {
            (source != &sample.source || *quality != sample.quality)
                && stamp.saturating_sub(*at) >= 1_000
        });
        if transition {
            if previous.is_some() {
                current.timeline.reading_changed(stamp);
            }
            current.timeline.quality.insert(
                sample.metric_id.clone(),
                (sample.source.clone(), sample.quality, stamp),
            );
            service.timeline.record(
                result.user,
                "reading_changed",
                timeline::reading(sample, false),
            );
        }
        current
            .samples
            .insert(sample.metric_id.clone(), sample.clone());
    }
    let stamp = platform::boottime_ms();
    if !result.samples.is_empty() && current.timeline.summary_due(stamp) {
        service.timeline.record(
            result.user,
            "readings",
            readings(current, stamp, false, |_| true),
        );
    }
    if ((sampled_hardware && current.capture.records_hardware(stamp))
        || (passive && !result.samples.is_empty()))
        && stamp >= current.timeline.next_detail
    {
        current.timeline.next_detail = stamp + 1_000;
        service.timeline.detail(
            result.user,
            current.capture.started(),
            "readings",
            readings(current, stamp, true, |metric| {
                !passive
                    || demanded_period(service.peers.values(), result.user, metric, now).is_some()
            }),
        );
    }
    if let Some((generation, readings)) = result.capture {
        let stamp = platform::boottime_ms();
        let foreground = foreground_task(current, stamp);
        let point = capture_point(
            current,
            foreground.as_ref(),
            result.foreground.as_ref(),
            readings,
            fresh_demand,
            stamp,
        );
        if current.capture.is_detailed() {
            if current.capture.generation(stamp) == Some(generation) {
                service.timeline.detail(
                    result.user,
                    current.capture.started(),
                    "fps_comparison",
                    timeline::comparison(&point),
                );
            }
        } else {
            current.capture.add(generation, point);
        }
    }
    service.sequence += 1;
    for peer in service
        .peers
        .values()
        .filter(|p| p.user == result.user && p.lease > now)
    {
        // The watch channel can replace an unread frame. Keep the latest readings in each frame.
        let mut samples: Vec<_> = if peer.observe_samples {
            if result.samples.is_empty() {
                continue;
            }
            current.samples.values().cloned().collect()
        } else {
            if !result
                .samples
                .iter()
                .any(|s| peer.demands.iter().any(|d| d.metric_id == s.metric_id))
            {
                continue;
            }
            peer.demands
                .iter()
                .filter_map(|d| current.samples.get(&d.metric_id).cloned())
                .collect()
        };
        for sample in &mut samples {
            let interval = peer.sample_period(current, &sample.metric_id, now);
            sample.valid_through_boottime_ms = Some(valid_through(sample, interval));
        }
        peer.telemetry.send_replace(Some(w::Telemetry {
            session_id: service.session.clone(),
            sequence: service.sequence,
            samples,
        }));
    }
}

fn readings(
    current: &User,
    stamp: u64,
    detailed: bool,
    requested: impl Fn(&str) -> bool,
) -> serde_json::Value {
    let include_fps = requested("fps")
        && (!detailed || current.capture.content() != w::CaptureContent::CaptureHardwareOnly);
    let detailed_hardware = detailed && !current.capture.passive(stamp);
    let additional = current
        .timeline
        .diagnostic_samples
        .values()
        .filter(|_| detailed_hardware);
    let samples: Vec<_> = current
        .samples
        .values()
        .filter(|sample| {
            !detailed_hardware
                || !current
                    .timeline
                    .diagnostic_samples
                    .contains_key(&sample.metric_id)
        })
        .chain(additional)
        .filter(|sample| requested(&sample.metric_id))
        .filter(|sample| include_fps || sample.metric_id != "fps")
        .map(|sample| {
            let period = current
                .config
                .items
                .iter()
                .find(|item| item.id == sample.metric_id)
                .map_or(stari_core::DEFAULT_INTERVAL_MS, |item| item.interval_ms);
            let period = if detailed_hardware
                && current
                    .timeline
                    .diagnostic_samples
                    .contains_key(&sample.metric_id)
            {
                2000
            } else {
                period
            };
            let mut entry = timeline::reading(sample, detailed);
            entry["age_ms"] = json!(stamp.saturating_sub(sample.boottime_ms));
            if sample.quality == w::Quality::Valid as i32 && sample_expired(sample, period, stamp) {
                entry["effective_quality"] = json!("STALE");
            } else {
                entry["effective_quality"] = entry["quality"].clone();
            }
            entry
        })
        .collect();
    let host = current.host.as_ref().map(|(_, _, report)| report);
    let latest_display = host.and_then(|report| report.display.as_ref());
    let selected_fps = include_fps.then(|| current.samples.get("fps")).flatten();
    let fps_reason = match selected_fps {
        Some(fps)
            if fps.quality != w::Quality::Valid as i32
                || sample_expired(fps, fps_interval_ms(current), stamp) =>
        {
            "no_valid_sample"
        }
        Some(fps)
            if current.config.fps_source.is_empty() && fps.source.starts_with("mtk.fpsgo") =>
        {
            "auto_foreground_fpsgo"
        }
        Some(fps)
            if current.config.fps_source.is_empty()
                && fps.source.starts_with("surfaceflinger.") =>
        {
            "auto_foreground_layer"
        }
        Some(fps)
            if current.config.fps_source.is_empty() && fps.source.starts_with("framework.task") =>
        {
            "auto_system_task"
        }
        Some(_) if current.config.fps_source.is_empty() => "auto_waiting",
        Some(_) => "explicit_source",
        None => "no_current_sample",
    };
    json!({
        "revision": current.revision, "fps_source": current.config.fps_source,
        "gpu_profile": current.config.gpu_profile, "power_multiplier": current.config.power_multiplier,
        "foreground_generation": current.foreground_generation, "readings": samples,
        "fps_selection": fps_reason, "host_report_boot_ms": host.map(|report| report.boottime_ms),
        "displayed_fps": latest_display.filter(|_| include_fps).and_then(|display| display.displayed_fps.as_ref())
            .map(|sample| timeline::reading(sample, detailed)),
        "systemui_fps": host.filter(|_| include_fps).and_then(|report| report.fps.as_ref()).map(|sample| timeline::reading(sample, detailed)),
    })
}

#[cfg(test)]
pub(super) async fn schedule(shared: Shared, worker: Worker, results: mpsc::Receiver<Finished>) {
    schedule_lane(shared, worker, results, None).await;
}

async fn schedule_lane(
    shared: Shared,
    worker: Worker,
    mut results: mpsc::Receiver<Finished>,
    lane: Option<Lane>,
) {
    let mut wakeup = shared.lock().await.sampler_wakeup.subscribe();
    let manages_fps = lane.is_none() || matches!(lane, Some(Lane::Fps));
    let mut next = Some(Instant::now());
    let mut busy = false;
    let mut pending: Vec<Job> = Vec::new();
    loop {
        let finished = tokio::select! {
            _ = async { tokio::time::sleep_until(next.unwrap().into()).await }, if next.is_some() => None,
            changed = wakeup.changed() => {
                if changed.is_err() { break; }
                None
            }
            result = results.recv() => {
                let Some(result) = result else { break };
                Some(result)
            }
        };
        let mut service = shared.lock().await;
        let now = Instant::now();
        let stamp = platform::boottime_ms();
        if manages_fps {
            service.notify_fps_demand();
            service.expire_captures(stamp);
        }
        if let Some(result) = finished {
            publish_samples(&mut service, result, now);
            busy = dispatch(&mut service, &worker, &mut pending);
        }
        next = None;
        if !busy {
            (pending, next) = due_for_lane(&service, now, stamp, lane);
            busy = dispatch(&mut service, &worker, &mut pending);
        }
        if busy {
            next = None;
        }
        if manages_fps {
            // These deadlines also matter when the worker is busy or no metric needs polling.
            for peer in service.peers.values().filter(|p| p.lease > now) {
                if peer.demands.iter().any(|d| d.metric_id == "fps") {
                    keep_earliest(&mut next, peer.lease);
                }
            }
            for user in service.users.values() {
                let deadline = user.capture.deadline(stamp);
                if deadline != 0 {
                    // Android boottime advances during suspend, while the sleep clock may not.
                    let delay = (deadline - stamp).min(CAPTURE_CLOCK_CHECK_MS);
                    keep_earliest(&mut next, now + Duration::from_millis(delay));
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn scheduler_uses_the_exact_configured_deadline() {
        let shared = std::sync::Arc::new(tokio::sync::Mutex::new(Service::new(
            crate::storage::Store(std::env::temp_dir().join("stari-test-deadlines")),
            vec![],
        )));
        super::super::settings::load_user(&shared, 0).await.unwrap();
        let mut service = shared.lock().await;
        let now = Instant::now();
        service
            .users
            .get_mut(&0)
            .unwrap()
            .last_sampled
            .insert("cpu".into(), now);
        service.peers.insert(
            1,
            Peer {
                user: 0,
                system_ui: false,
                observe_samples: false,
                demands: vec![w::Demand {
                    metric_id: "cpu".into(),
                    interval_ms: 750,
                }],
                lease: now + Duration::from_secs(30),
                out: mpsc::channel(1).0,
                telemetry: tokio::sync::watch::channel(None).0,
                layout: tokio::sync::watch::channel(None).0,
            },
        );
        let deadline = now + Duration::from_millis(750);
        let (jobs, next) = due_for_lane(
            &service,
            now + Duration::from_millis(749),
            1000,
            Some(Lane::Hardware),
        );
        assert!(jobs.is_empty());
        assert_eq!(next, Some(deadline));
        let (jobs, _) = due_for_lane(&service, deadline, 1001, Some(Lane::Hardware));
        assert_eq!(jobs[0].ids, ["cpu"]);
        service.peers.clear();
        let (jobs, next) = due_for_lane(&service, deadline, 1001, Some(Lane::Hardware));
        assert!(jobs.is_empty());
        assert_eq!(next, None);
    }

    #[tokio::test]
    async fn passive_snapshot_excludes_inactive_metrics_and_marks_missing_fps() {
        let shared = std::sync::Arc::new(tokio::sync::Mutex::new(Service::new(
            crate::storage::Store(std::env::temp_dir().join("stari-test-passive")),
            vec![],
        )));
        super::super::settings::load_user(&shared, 0).await.unwrap();
        let mut service = shared.lock().await;
        let user = service.users.get_mut(&0).unwrap();
        user.capture = user
            .capture
            .next_run(
                1000,
                true,
                w::CaptureOptions {
                    content: w::CaptureContent::CapturePassive as i32,
                    duration_seconds: 60,
                },
            )
            .unwrap();
        for id in ["cpu", "gpu", "fps"] {
            user.samples.insert(
                id.into(),
                w::Sample {
                    metric_id: id.into(),
                    boottime_ms: 1100,
                    ..Default::default()
                },
            );
        }
        let snapshot = readings(user, 1200, true, |id| id == "cpu");
        assert_eq!(snapshot["readings"].as_array().unwrap().len(), 1);
        assert_eq!(snapshot["readings"][0]["metric"], "cpu");
        assert_eq!(snapshot["fps_selection"], "no_current_sample");
        assert_eq!(
            readings(user, 1200, true, |_| true)["fps_selection"],
            "no_valid_sample"
        );
    }

    #[test]
    fn faster_summaries_follow_changes_then_return_to_the_stable_rate() {
        let mut history = TimelineState::default();
        assert!(history.summary_due(1000));
        assert!(!history.summary_due(10_000));
        history.reading_changed(11_000);
        assert!(!history.summary_due(25_999));
        for time in [26_000, 41_000, 56_000, 71_000] {
            assert!(history.summary_due(time));
        }
        assert!(!history.summary_due(86_000));
        assert!(history.summary_due(101_000));
    }
}
