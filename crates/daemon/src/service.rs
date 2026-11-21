use crate::{frame, platform, storage::Store};
use stari_protocol::wire::{self as w, request, response};
use std::{
    collections::{BTreeMap, HashMap},
    io,
    sync::Arc,
    time::{Duration, Instant},
};
use tokio::{
    io::{AsyncRead, AsyncWrite},
    sync::{Mutex, mpsc, oneshot, watch},
};

type Shared = Arc<Mutex<Service>>;
struct User {
    revision: u64,
    config: w::Configuration,
    samples: BTreeMap<String, w::Sample>,
    host: Option<(u64, Instant, w::HostReport)>,
    layout_preview: Option<(u64, w::LayoutPreview)>,
    next: HashMap<String, Instant>,
    fps_requested: bool,
}
struct Peer {
    user: u32,
    system_ui: bool,
    demands: Vec<w::Demand>,
    lease: Instant,
    out: mpsc::Sender<w::Response>,
    telemetry: watch::Sender<Option<w::Telemetry>>,
    layout: watch::Sender<Option<w::LayoutPreview>>,
}
pub struct Service {
    store: Store,
    users: HashMap<u32, User>,
    peers: HashMap<u64, Peer>,
    capabilities: Vec<w::Capability>,
    session: String,
    start: Instant,
    serial: u64,
    sequence: u64,
    device: String,
    // Serialize persistence/CAS; sampling and readers do not acquire this gate.
    commit: Arc<Mutex<()>>,
}
impl Service {
    pub fn new(store: Store, capabilities: Vec<w::Capability>) -> Self {
        Self {
            store,
            users: HashMap::new(),
            peers: HashMap::new(),
            capabilities,
            session: platform::session(),
            start: Instant::now(),
            serial: 0,
            sequence: 0,
            device: platform::device(),
            commit: Arc::new(Mutex::new(())),
        }
    }
    fn state(&self, user: u32, id: u64) -> w::Response {
        let u = &self.users[&user];
        let now = platform::boottime_ms();
        let samples = u
            .samples
            .values()
            .cloned()
            .map(|mut s| {
                let period = u
                    .config
                    .items
                    .iter()
                    .find(|i| i.id == s.metric_id)
                    .map_or(1000, |i| i.interval_ms);
                let expiry = if s.metric_id == "fps" {
                    3000
                } else {
                    u64::from(period).max(1000) * 3
                };
                if now.saturating_sub(s.boottime_ms) > expiry {
                    s.quality = w::Quality::Stale as i32;
                }
                s
            })
            .collect();
        let host_report = u.host.as_ref().map(|(_, time, h)| {
            let mut h = h.clone();
            if time.elapsed() > Duration::from_secs(30) {
                h.attached = false;
                h.detail = "SystemUI report expired".into();
            }
            h
        });
        let mut capabilities = self.capabilities.clone();
        if let Some(fps) =
            host_fps(u, now).filter(|sample| sample.quality == w::Quality::Valid as i32)
            && let Some(capability) = capabilities.iter_mut().find(|c| c.metric_id == "fps")
        {
            capability.available = matches!(
                w::Quality::try_from(fps.quality),
                Ok(w::Quality::Valid | w::Quality::WarmingUp | w::Quality::Stale)
            );
            capability.source = fps.source;
            capability.detail = fps.detail;
        }
        reply(
            id,
            response::Body::State(w::State {
                protocol_version: stari_protocol::VERSION,
                backend_version: env!("CARGO_PKG_VERSION").into(),
                session_id: self.session.clone(),
                revision: u.revision,
                config: Some(u.config.clone()),
                samples,
                capabilities,
                active_clients: self.peers.values().filter(|p| p.user == user).count() as u32,
                uptime_ms: self.start.elapsed().as_millis() as u64,
                device: self.device.clone(),
                host_report,
                host_fps_requested: self.fps_requested(user),
            }),
        )
    }
    fn broadcast_state(&mut self, user: u32) {
        let message = self.state(user, 0);
        // A peer that cannot drain control messages is disconnected; telemetry is latest-only.
        self.peers
            .retain(|_, p| p.user != user || p.out.try_send(message.clone()).is_ok());
    }
    fn publish_layout(&self, user: u32, preview: w::LayoutPreview) {
        for peer in self
            .peers
            .values()
            .filter(|p| p.user == user && p.system_ui)
        {
            peer.layout.send_replace(Some(preview.clone()));
        }
    }
    fn clear_layout(&mut self, user: u32) {
        let current = self.users.get_mut(&user).unwrap();
        if current.layout_preview.take().is_some() {
            let revision = current.revision;
            self.publish_layout(
                user,
                w::LayoutPreview {
                    revision,
                    ..Default::default()
                },
            );
        }
    }
    fn fps_requested(&self, user: u32) -> bool {
        self.peers.values().any(|p| {
            p.user == user
                && p.lease > Instant::now()
                && p.demands.iter().any(|d| d.metric_id == "fps")
        })
    }
    fn notify_fps_demand(&mut self) {
        let changed: Vec<_> = self
            .users
            .iter()
            .filter_map(|(&id, u)| (u.fps_requested != self.fps_requested(id)).then_some(id))
            .collect();
        for user in changed {
            let value = self.fps_requested(user);
            let u = self.users.get_mut(&user).unwrap();
            u.fps_requested = value;
            if !value {
                u.samples.remove("fps");
            }
            self.broadcast_state(user);
        }
    }
}

fn reply(id: u64, body: response::Body) -> w::Response {
    w::Response {
        id,
        body: Some(body),
    }
}
fn failure(id: u64, code: &str, message: impl Into<String>, revision: u64) -> w::Response {
    reply(
        id,
        response::Body::Error(w::Failure {
            code: code.into(),
            message: message.into(),
            current_revision: revision,
        }),
    )
}

async fn load_user(shared: &Shared, user: u32) -> io::Result<()> {
    let (store, gate) = {
        let s = shared.lock().await;
        (s.store.clone(), s.commit.clone())
    };
    let _guard = gate.lock().await;
    if shared.lock().await.users.contains_key(&user) {
        return Ok(());
    }
    let (revision, config) = tokio::task::spawn_blocking(move || store.load(user))
        .await
        .map_err(io::Error::other)??;
    shared.lock().await.users.insert(
        user,
        User {
            revision,
            config,
            samples: BTreeMap::new(),
            host: None,
            layout_preview: None,
            next: HashMap::new(),
            fps_requested: false,
        },
    );
    Ok(())
}

// Role comes from the authenticated transport (Binder/PackageManager on Android),
// not from a hard-coded UID or the client's self-reported Hello name.
pub async fn connect<R, W>(mut input: R, mut output: W, uid: u32, system_ui: bool, shared: Shared)
where
    R: AsyncRead + Unpin + Send + 'static,
    W: AsyncWrite + Unpin + Send + 'static,
{
    let hello = match tokio::time::timeout(
        Duration::from_secs(5),
        frame::read::<_, w::Request>(&mut input),
    )
    .await
    {
        Ok(Ok(r)) => r,
        _ => return,
    };
    let valid = matches!(&hello.body, Some(request::Body::Hello(h)) if h.protocol_version == stari_protocol::VERSION && h.client_name.len() <= 64 && h.client_version.len() <= 64);
    if !valid || hello.id == 0 {
        let _ = frame::write(
            &mut output,
            &failure(
                hello.id,
                "PROTOCOL_VERSION",
                "Hello protocol version 1 required",
                0,
            ),
        )
        .await;
        return;
    }
    let user = uid / 100_000;
    if let Err(error) = load_user(&shared, user).await {
        let _ = frame::write(
            &mut output,
            &failure(hello.id, "STORAGE", error.to_string(), 0),
        )
        .await;
        return;
    }
    let (out, mut controls) = mpsc::channel::<w::Response>(16);
    let (telemetry, mut live) = watch::channel::<Option<w::Telemetry>>(None);
    let (layout, mut layouts) = watch::channel::<Option<w::LayoutPreview>>(None);
    let key = {
        let mut service = shared.lock().await;
        if service.peers.len() >= 16 {
            return;
        }
        service.serial += 1;
        let key = service.serial;
        if system_ui && let Some((_, preview)) = &service.users[&user].layout_preview {
            layout.send_replace(Some(preview.clone()));
        }
        service.peers.insert(
            key,
            Peer {
                user,
                system_ui,
                demands: Vec::new(),
                lease: Instant::now(),
                out: out.clone(),
                telemetry,
                layout,
            },
        );
        let _ = out.try_send(service.state(user, hello.id));
        key
    };
    let writer = tokio::spawn(async move {
        loop {
            let message = tokio::select! {
                biased;
                message = controls.recv() => match message { Some(v) => v, None => break },
                changed = layouts.changed() => {
                    if changed.is_err() { break; }
                    let Some(data) = layouts.borrow_and_update().clone() else { continue };
                    reply(0, response::Body::LayoutPreview(data))
                }
                changed = live.changed() => {
                    if changed.is_err() { break; }
                    let Some(data) = live.borrow_and_update().clone() else { continue };
                    reply(0, response::Body::Telemetry(data))
                }
            };
            match tokio::time::timeout(Duration::from_secs(5), frame::write(&mut output, &message))
                .await
            {
                Ok(Ok(())) => {}
                _ => break,
            }
        }
    });
    loop {
        let request = tokio::select! {
            result = frame::read::<_, w::Request>(&mut input) => match result { Ok(v) => v, Err(_) => break },
            _ = out.closed() => break,
        };
        if request.id == 0 {
            break;
        }
        let response = handle(key, request, &shared).await;
        if tokio::time::timeout(Duration::from_secs(5), out.send(response))
            .await
            .is_err()
        {
            break;
        }
        // Yield also limits a malicious authorized peer from starving the scheduler.
        tokio::task::yield_now().await;
    }
    let mut service = shared.lock().await;
    service.peers.remove(&key);
    if service.users[&user]
        .layout_preview
        .as_ref()
        .is_some_and(|(owner, _)| *owner == key)
    {
        service.clear_layout(user);
    }
    service.notify_fps_demand();
    if let Some(u) = service.users.get_mut(&user)
        && u.host.as_ref().is_some_and(|(owner, _, _)| *owner == key)
    {
        u.host = None;
    }
    drop(service);
    writer.abort();
}

async fn handle(key: u64, request: w::Request, shared: &Shared) -> w::Response {
    let id = request.id;
    let (user, system_ui, revision) = {
        let s = shared.lock().await;
        let Some(p) = s.peers.get(&key) else {
            return failure(id, "CLOSED", "Connection closed", 0);
        };
        (p.user, p.system_ui, s.users[&p.user].revision)
    };
    match request.body {
        Some(request::Body::GetState(_)) => shared.lock().await.state(user, id),
        Some(request::Body::Subscribe(subscription)) => {
            if subscription.demands.len() > 13
                || subscription.demands.iter().any(|d| {
                    !stari_core::metric_ids().contains(&d.metric_id.as_str())
                        || !(250..=60_000).contains(&d.interval_ms)
                })
            {
                return failure(id, "VALIDATION", "Invalid subscription", revision);
            }
            let mut service = shared.lock().await;
            if let Some(peer) = service.peers.get_mut(&key) {
                peer.demands = if subscription.active {
                    subscription.demands
                } else {
                    Vec::new()
                };
                peer.lease = Instant::now()
                    + Duration::from_millis(u64::from(subscription.lease_ms.clamp(1000, 30_000)));
            }
            service.notify_fps_demand();
            service.state(user, id)
        }
        Some(request::Body::ExportConfig(_)) => {
            let config = shared.lock().await.users[&user].config.clone();
            match stari_core::export_config(&config) {
                Ok(json) => reply(id, response::Body::ExportedConfig(json)),
                Err(e) => failure(id, "EXPORT", e, revision),
            }
        }
        Some(request::Body::SetConfig(change)) => {
            let Some(config) = change.config else {
                return failure(id, "VALIDATION", "Configuration missing", revision);
            };
            commit(shared, user, id, Some(change.expected_revision), config).await
        }
        Some(request::Body::LayoutPreview(preview)) => {
            if system_ui {
                return failure(
                    id,
                    "FORBIDDEN",
                    "Only the app can preview a layout",
                    revision,
                );
            }
            let mut service = shared.lock().await;
            let current = service.users.get_mut(&user).unwrap();
            if let Some(profile) = &preview.profile {
                if preview.revision != current.revision {
                    return failure(id, "REVISION_CONFLICT", "Layout changed", current.revision);
                }
                let mut config = current.config.clone();
                if preview.landscape {
                    config.landscape_profile = Some(profile.clone());
                } else {
                    config.portrait_profile = Some(profile.clone());
                }
                if let Err(error) = stari_core::validate_config(&config) {
                    return failure(id, "VALIDATION", error, current.revision);
                }
                current.layout_preview = Some((key, preview.clone()));
                service.publish_layout(user, preview.clone());
            } else if current
                .layout_preview
                .as_ref()
                .is_some_and(|(owner, _)| *owner == key)
            {
                service.clear_layout(user);
            }
            reply(id, response::Body::LayoutPreview(preview))
        }
        Some(request::Body::ResetConfig(_)) => {
            let Some(expected) = request.expected_revision else {
                return failure(
                    id,
                    "REVISION_REQUIRED",
                    "Refresh settings and send the observed revision",
                    revision,
                );
            };
            commit(
                shared,
                user,
                id,
                Some(expected),
                stari_core::default_config(),
            )
            .await
        }
        Some(request::Body::ImportConfig(json)) => {
            let Some(expected) = request.expected_revision else {
                return failure(
                    id,
                    "REVISION_REQUIRED",
                    "Refresh settings and send the observed revision",
                    revision,
                );
            };
            match stari_core::import_config(&json) {
                Ok(config) => commit(shared, user, id, Some(expected), config).await,
                Err(e) => failure(id, "VALIDATION", e, revision),
            }
        }
        Some(request::Body::HostReport(mut report)) => {
            if !system_ui {
                return failure(
                    id,
                    "FORBIDDEN",
                    "Only SystemUI can report host status",
                    revision,
                );
            }
            if report.detail.len() > 4096 || report.mode.len() > 32 || report.version.len() > 64 {
                return failure(id, "VALIDATION", "Oversized host report", revision);
            }
            report.boottime_ms = platform::boottime_ms();
            if let Some(fps) = &report.fps
                && !valid_fps(fps, report.boottime_ms)
            {
                return failure(id, "VALIDATION", "Invalid or unscoped FPS sample", revision);
            }
            let mut service = shared.lock().await;
            service.users.get_mut(&user).unwrap().host =
                Some((key, Instant::now(), report.clone()));
            for peer in service.peers.values().filter(|p| p.user == user) {
                let _ = peer
                    .out
                    .try_send(reply(0, response::Body::HostReport(report.clone())));
            }
            reply(id, response::Body::HostReport(report))
        }
        _ => failure(id, "REQUEST", "Unknown or repeated Hello request", revision),
    }
}

async fn commit(
    shared: &Shared,
    user: u32,
    id: u64,
    expected: Option<u64>,
    mut config: w::Configuration,
) -> w::Response {
    if let Err(error) = stari_core::validate_config(&config) {
        return failure(id, "VALIDATION", error, 0);
    }
    stari_core::migrate_landscape_only(&mut config);
    let gate = shared.lock().await.commit.clone();
    let _guard = gate.lock().await;
    let (store, revision) = {
        let s = shared.lock().await;
        (s.store.clone(), s.users[&user].revision)
    };
    if expected != Some(revision) {
        return failure(
            id,
            "REVISION_CONFLICT",
            "Refresh settings before saving",
            revision,
        );
    }
    let Some(next_revision) = revision.checked_add(1) else {
        return failure(id, "STORAGE", "Revision exhausted", revision);
    };
    let stored = config.clone();
    match tokio::task::spawn_blocking(move || store.save(user, next_revision, stored)).await {
        Ok(Ok(())) => {}
        result => {
            return failure(
                id,
                "STORAGE",
                format!("Could not confirm durable configuration save: {result:?}"),
                revision,
            );
        }
    }
    let mut s = shared.lock().await;
    let u = s.users.get_mut(&user).unwrap();
    let gpu_changed = u.config.gpu_profile != config.gpu_profile;
    let power_changed = u.config.power_multiplier != config.power_multiplier;
    if gpu_changed {
        u.samples.remove("gpu");
    }
    if power_changed {
        u.samples.remove("battery_power");
    }
    u.revision = next_revision;
    u.config = config;
    u.next.clear();
    if gpu_changed || power_changed {
        for peer in s.peers.values().filter(|p| p.user == user) {
            peer.telemetry.send_replace(None);
        }
    }
    s.broadcast_state(user);
    s.clear_layout(user);
    s.state(user, id)
}

pub struct Job {
    user: u32,
    revision: u64,
    ids: Vec<String>,
    profile: String,
    multiplier: f64,
}
pub struct Finished {
    user: u32,
    revision: u64,
    samples: Vec<w::Sample>,
}

fn valid_fps(sample: &w::Sample, now: u64) -> bool {
    let source = sample.source.strip_prefix("framework.task:");
    let identity = source
        .and_then(|s| s.split_once(':'))
        .is_some_and(|(id, package)| {
            id.parse::<u32>().is_ok()
                && !package.is_empty()
                && package.len() <= 255
                && package
                    .chars()
                    .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_'))
        });
    // Unavailable/stale results carry the same target identity where known.
    sample.metric_id == "fps"
        && sample.unit == "fps"
        && sample.value.is_finite()
        && (0.0..=1000.0).contains(&sample.value)
        && sample.source.len() <= 320
        && sample.detail.len() <= 4096
        && sample.text.len() <= 256
        && sample.values.len() <= 16
        && (sample.quality != w::Quality::Valid as i32
            || (identity
                && sample.boottime_ms <= now
                && now.saturating_sub(sample.boottime_ms) <= 5000))
}

fn host_fps(user: &User, now: u64) -> Option<w::Sample> {
    let (_, received, report) = user.host.as_ref()?;
    if received.elapsed() > Duration::from_secs(30) {
        return None;
    }
    let mut sample = report.fps.clone()?;
    if sample.quality == w::Quality::Valid as i32 && now.saturating_sub(sample.boottime_ms) > 3000 {
        sample.quality = w::Quality::Stale as i32;
        sample.detail = "Task FPS callback expired".into();
    }
    Some(sample)
}

fn prefer_task_fps(root: &w::Sample, task: Option<w::Sample>) -> w::Sample {
    task.filter(|sample| sample.quality == w::Quality::Valid as i32)
        .unwrap_or_else(|| root.clone())
}
type Worker = std::sync::mpsc::SyncSender<Job>;
type WorkerStart = (
    Worker,
    mpsc::Receiver<Finished>,
    oneshot::Receiver<Vec<w::Capability>>,
);

pub fn worker() -> WorkerStart {
    let (jobs, input) = std::sync::mpsc::sync_channel::<Job>(1);
    let (output, results) = mpsc::channel(1);
    let (capabilities, ready) = oneshot::channel();
    std::thread::Builder::new()
        .name("stari-sampler".into())
        .spawn(move || {
            let collector = stari_core::Collector::new();
            let _ = capabilities.send(collector.capabilities());
            let mut collectors = HashMap::from([(0, collector)]);
            while let Ok(job) = input.recv() {
                let samples = collectors
                    .entry(job.user)
                    .or_insert_with(stari_core::Collector::new)
                    .sample(&job.ids, &job.profile, job.multiplier);
                if output
                    .blocking_send(Finished {
                        user: job.user,
                        revision: job.revision,
                        samples,
                    })
                    .is_err()
                {
                    break;
                }
            }
        })
        .expect("sampling thread");
    (jobs, results, ready)
}

pub async fn schedule(shared: Shared, worker: Worker, mut results: mpsc::Receiver<Finished>) {
    let mut timer = tokio::time::interval(Duration::from_millis(100));
    timer.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    let mut busy = false;
    let mut pending: Vec<Job> = Vec::new();
    loop {
        tokio::select! {
            _ = timer.tick() => {
                let mut service = shared.lock().await;
                service.notify_fps_demand();
                if busy { continue; }
                let now = Instant::now();
                let mut aggregate: BTreeMap<(u32, String), u32> = BTreeMap::new();
                for peer in service.peers.values().filter(|p| p.lease > now) {
                    for demand in &peer.demands {
                        if matches!(demand.metric_id.as_str(), "time" | "date") { continue; }
                        aggregate.entry((peer.user, demand.metric_id.clone())).and_modify(|period| *period = (*period).min(demand.interval_ms)).or_insert(demand.interval_ms);
                    }
                }
                let mut groups: BTreeMap<u32, Vec<String>> = BTreeMap::new();
                for ((user, metric), period) in aggregate {
                    let u = service.users.get_mut(&user).unwrap();
                    if u.next.get(&metric).is_none_or(|due| now >= *due) {
                        u.next.insert(metric.clone(), now + Duration::from_millis(u64::from(period)));
                        groups.entry(user).or_default().push(metric);
                    }
                }
                pending = groups.into_iter().map(|(user, ids)| {
                    let u = &service.users[&user];
                    Job { user, revision: u.revision, ids, profile: u.config.gpu_profile.clone(), multiplier: u.config.power_multiplier }
                }).collect();
                if let Some(job) = pending.pop() {
                    busy = worker.try_send(job).is_ok();
                }
            }
            result = results.recv() => {
                let Some(mut result) = result else { break };
                let mut service = shared.lock().await;
                if service.users.get(&result.user).is_some_and(|u| u.revision == result.revision) {
                    for sample in &mut result.samples {
                        if sample.metric_id == "fps"
                            && let Some(fps) = host_fps(&service.users[&result.user], platform::boottime_ms()) {
                            *sample = prefer_task_fps(sample, Some(fps));
                        }
                    }
                    let now = Instant::now();
                    service.sequence += 1;
                    let sequence = service.sequence;
                    let session_id = service.session.clone();
                    for sample in &result.samples { service.users.get_mut(&result.user).unwrap().samples.insert(sample.metric_id.clone(), sample.clone()); }
                    for peer in service.peers.values().filter(|p| p.user == result.user && p.lease > now) {
                        let samples: Vec<_> = result.samples.iter().filter(|s| peer.demands.iter().any(|d| d.metric_id == s.metric_id)).cloned().collect();
                        if !samples.is_empty() { peer.telemetry.send_replace(Some(w::Telemetry { session_id: session_id.clone(), sequence, samples })); }
                    }
                }
                busy = false;
                // Recheck leases immediately before each queued user's work.
                while let Some(job) = pending.pop() {
                    if service.peers.values().any(|p| p.user == job.user && p.lease > Instant::now() && !p.demands.is_empty()) {
                        busy = worker.try_send(job).is_ok();
                        break;
                    }
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fps_identity_and_callback_time_are_required_for_valid_value() {
        let now = 20_000;
        let mut sample = w::Sample {
            metric_id: "fps".into(),
            unit: "fps".into(),
            source: "framework.task:42:com.example.game".into(),
            quality: w::Quality::Valid as i32,
            boottime_ms: now,
            value: 0.0,
            ..Default::default()
        };
        assert!(valid_fps(&sample, now)); // A task can genuinely present zero frames.
        sample.source = "display.refresh_rate".into();
        assert!(!valid_fps(&sample, now));
        sample.source = "framework.task:42:com.example.game".into();
        sample.boottime_ms = now - 6000;
        assert!(!valid_fps(&sample, now));
        sample.boottime_ms = now + 1;
        assert!(!valid_fps(&sample, now));
        sample.boottime_ms = now;
        sample.value = f64::NAN;
        assert!(!valid_fps(&sample, now));
    }

    #[test]
    fn unavailable_task_fps_keeps_kernel_fallback() {
        let root = w::Sample {
            metric_id: "fps".into(),
            unit: "fps".into(),
            source: "mtk.fpsgo:/sys/kernel/fpsgo/fstb/fpsgo_status".into(),
            quality: w::Quality::Valid as i32,
            value: 47.0,
            ..Default::default()
        };
        let warming = w::Sample {
            metric_id: "fps".into(),
            quality: w::Quality::WarmingUp as i32,
            ..Default::default()
        };
        assert_eq!(prefer_task_fps(&root, Some(warming)).value, 47.0);
        let task = w::Sample {
            quality: w::Quality::Valid as i32,
            value: 59.0,
            ..Default::default()
        };
        assert_eq!(prefer_task_fps(&root, Some(task)).value, 59.0);
        assert_eq!(prefer_task_fps(&root, None).value, 47.0);
    }

    #[tokio::test]
    async fn no_sampling_without_live_lease_and_fps_request_expires() {
        let path = std::env::temp_dir().join(format!("stari-lease-{}", std::process::id()));
        let shared = Arc::new(Mutex::new(Service::new(Store(path), vec![])));
        let (out, _controls) = mpsc::channel(16);
        let (telemetry, _live) = watch::channel(None);
        let (layout, _layouts) = watch::channel(None);
        {
            let mut s = shared.lock().await;
            s.users.insert(
                0,
                User {
                    revision: 0,
                    config: stari_core::default_config(),
                    samples: BTreeMap::new(),
                    host: None,
                    layout_preview: None,
                    next: HashMap::new(),
                    fps_requested: false,
                },
            );
            s.peers.insert(
                1,
                Peer {
                    user: 0,
                    system_ui: true,
                    demands: vec![
                        w::Demand {
                            metric_id: "cpu".into(),
                            interval_ms: 250,
                        },
                        w::Demand {
                            metric_id: "fps".into(),
                            interval_ms: 1000,
                        },
                    ],
                    lease: Instant::now() - Duration::from_secs(1),
                    out,
                    telemetry,
                    layout,
                },
            );
        }
        let (jobs, input) = std::sync::mpsc::sync_channel(1);
        let (output, results) = mpsc::channel(1);
        let task = tokio::spawn(schedule(shared.clone(), jobs, results));
        tokio::time::sleep(Duration::from_millis(150)).await;
        assert!(input.try_recv().is_err());
        assert!(!shared.lock().await.fps_requested(0));
        shared.lock().await.peers.get_mut(&1).unwrap().lease =
            Instant::now() + Duration::from_secs(10);
        let job = tokio::time::timeout(Duration::from_secs(2), async {
            loop {
                if let Ok(job) = input.try_recv() {
                    break job;
                }
                tokio::time::sleep(Duration::from_millis(10)).await;
            }
        })
        .await
        .unwrap();
        assert_eq!(job.ids.len(), 2);
        assert!(shared.lock().await.users[&0].fps_requested);
        shared.lock().await.peers.get_mut(&1).unwrap().lease =
            Instant::now() - Duration::from_secs(1);
        output
            .send(Finished {
                user: 0,
                revision: 0,
                samples: vec![],
            })
            .await
            .unwrap();
        tokio::time::sleep(Duration::from_millis(150)).await;
        assert!(!shared.lock().await.users[&0].fps_requested);
        assert!(input.try_recv().is_err());
        task.abort();
    }

    #[tokio::test]
    async fn protocol_handshake_persistence_and_cas() {
        let dir = std::env::temp_dir().join(format!("stari-service-{}", std::process::id()));
        let shared = Arc::new(Mutex::new(Service::new(
            Store::initialize(dir.clone()).unwrap(),
            vec![],
        )));
        let (mut client, server) = tokio::io::duplex(64 * 1024);
        let (r, w) = tokio::io::split(server);
        let task = tokio::spawn(connect(r, w, 0, false, shared.clone()));
        let request = w::Request {
            id: 1,
            expected_revision: None,
            body: Some(request::Body::Hello(w::Hello {
                protocol_version: 1,
                ..Default::default()
            })),
        };
        frame::write(&mut client, &request).await.unwrap();
        assert!(matches!(
            frame::read::<_, w::Response>(&mut client)
                .await
                .unwrap()
                .body,
            Some(response::Body::State(_))
        ));
        let mut config = stari_core::default_config();
        {
            let mut service = shared.lock().await;
            let user = service.users.get_mut(&0).unwrap();
            for id in ["cpu", "gpu", "battery_power"] {
                user.samples.insert(
                    id.into(),
                    w::Sample {
                        metric_id: id.into(),
                        boottime_ms: platform::boottime_ms(),
                        ..Default::default()
                    },
                );
            }
        }
        config.offset_x_dp = 12;
        let Some(response::Body::State(state)) =
            commit(&shared, 0, 2, Some(0), config.clone()).await.body
        else {
            panic!("Layout save failed");
        };
        assert_eq!(state.revision, 1);
        assert_eq!(state.samples.len(), 3);
        assert!(
            matches!(commit(&shared, 0, 3, Some(0), config.clone()).await.body, Some(response::Body::Error(w::Failure { code, .. })) if code == "REVISION_CONFLICT")
        );
        config.gpu_profile = "mtk".into();
        config.power_multiplier = 1.0;
        let Some(response::Body::State(state)) = commit(&shared, 0, 4, Some(1), config).await.body
        else {
            panic!("Calibration save failed");
        };
        assert_eq!(state.samples.len(), 1);
        assert_eq!(state.samples[0].metric_id, "cpu");
        assert_eq!(Store(dir.clone()).load(0).unwrap().0, 2);
        drop(client);
        task.await.unwrap();
        std::fs::remove_dir_all(dir).unwrap();
    }
    #[tokio::test]
    async fn transport_uid_controls_user_and_host_privileges() {
        async fn exchange(
            client: &mut tokio::io::DuplexStream,
            id: u64,
            body: request::Body,
        ) -> w::Response {
            frame::write(
                client,
                &w::Request {
                    id,
                    body: Some(body),
                    expected_revision: None,
                },
            )
            .await
            .unwrap();
            loop {
                let response: w::Response = frame::read(client).await.unwrap();
                if response.id == id {
                    return response;
                }
            }
        }
        let dir = std::env::temp_dir().join(format!("stari-uid-{}", std::process::id()));
        let shared = Arc::new(Mutex::new(Service::new(
            Store::initialize(dir.clone()).unwrap(),
            vec![],
        )));
        let mut clients = Vec::new();
        let mut tasks = Vec::new();
        for (uid, host) in [
            (10205, false),
            (1010205, false),
            (10042, true),
            (1000, false),
            (110042, true),
        ] {
            let (mut client, server) = tokio::io::duplex(64 * 1024);
            let (input, output) = tokio::io::split(server);
            tasks.push(tokio::spawn(connect(
                input,
                output,
                uid,
                host,
                shared.clone(),
            )));
            // A claimed name does not grant host rights or select another Android user.
            assert!(
                exchange(
                    &mut client,
                    1,
                    request::Body::Hello(w::Hello {
                        protocol_version: 1,
                        client_name: "systemui".into(),
                        ..Default::default()
                    })
                )
                .await
                .body
                .is_some_and(|b| matches!(b, response::Body::State(_)))
            );
            clients.push(client);
        }
        let denied = exchange(
            &mut clients[0],
            2,
            request::Body::HostReport(w::HostReport::default()),
        )
        .await;
        assert!(
            matches!(denied.body, Some(response::Body::Error(w::Failure { code, .. })) if code == "FORBIDDEN")
        );
        assert!(matches!(
            exchange(
                &mut clients[2],
                2,
                request::Body::HostReport(w::HostReport::default())
            )
            .await
            .body,
            Some(response::Body::HostReport(_))
        ));
        // UID 1000 alone does not grant host rights; a vendor SystemUI can have
        // a normal application UID, including in secondary Android users.
        assert!(
            matches!(exchange(&mut clients[3], 2, request::Body::HostReport(w::HostReport::default()))
            .await.body, Some(response::Body::Error(w::Failure { code, .. })) if code == "FORBIDDEN")
        );
        assert!(matches!(
            exchange(
                &mut clients[4],
                2,
                request::Body::HostReport(w::HostReport::default())
            )
            .await
            .body,
            Some(response::Body::HostReport(_))
        ));
        let mut config = stari_core::default_config();
        config.offset_x_dp = 23;
        let saved = exchange(
            &mut clients[1],
            2,
            request::Body::SetConfig(w::ConfigChange {
                expected_revision: 0,
                config: Some(config),
            }),
        )
        .await;
        assert!(matches!(
            saved.body,
            Some(response::Body::State(w::State { revision: 1, .. }))
        ));
        let primary = exchange(&mut clients[0], 3, request::Body::GetState(true)).await;
        let Some(response::Body::State(primary)) = primary.body else {
            panic!("Expected state")
        };
        assert_eq!(primary.revision, 0);
        assert_eq!(primary.config.unwrap().offset_x_dp, 0);
        assert_eq!(Store(dir.clone()).load(10).unwrap().0, 1);

        let mut profile = stari_core::default_config().portrait_profile.unwrap();
        profile.offset_x_dp = 31;
        let preview = w::LayoutPreview {
            profile: Some(profile),
            ..Default::default()
        };
        assert!(matches!(
            exchange(&mut clients[2], 3, request::Body::LayoutPreview(preview.clone())).await.body,
            Some(response::Body::Error(w::Failure { code, .. })) if code == "FORBIDDEN"
        ));
        assert!(matches!(
            exchange(
                &mut clients[0],
                4,
                request::Body::LayoutPreview(preview.clone())
            )
            .await
            .body,
            Some(response::Body::LayoutPreview(_))
        ));
        async fn read_preview(client: &mut tokio::io::DuplexStream) -> w::LayoutPreview {
            tokio::time::timeout(Duration::from_secs(1), async {
                loop {
                    let message: w::Response = frame::read(client).await.unwrap();
                    if let Some(response::Body::LayoutPreview(preview)) = message.body {
                        break preview;
                    }
                }
            })
            .await
            .unwrap()
        }
        assert_eq!(read_preview(&mut clients[2]).await, preview);
        assert_eq!(Store(dir.clone()).load(0).unwrap().0, 0);
        drop(clients.remove(0));
        assert!(read_preview(&mut clients[1]).await.profile.is_none());
        drop(clients);
        for task in tasks {
            task.await.unwrap();
        }
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[tokio::test]
    async fn non_hello_and_wrong_version_rejected() {
        for body in [
            request::Body::GetState(true),
            request::Body::Hello(w::Hello {
                protocol_version: 99,
                ..Default::default()
            }),
        ] {
            let dir = std::env::temp_dir().join("stari-invalid-no-persistence");
            let s = Arc::new(Mutex::new(Service::new(Store(dir), vec![])));
            let (mut a, b) = tokio::io::duplex(1024);
            let (r, w) = tokio::io::split(b);
            let task = tokio::spawn(connect(r, w, 0, false, s));
            frame::write(
                &mut a,
                &w::Request {
                    id: 1,
                    expected_revision: None,
                    body: Some(body),
                },
            )
            .await
            .unwrap();
            assert!(matches!(
                frame::read::<_, w::Response>(&mut a).await.unwrap().body,
                Some(response::Body::Error(_))
            ));
            task.await.unwrap();
        }
    }
}
