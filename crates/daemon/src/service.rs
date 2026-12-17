use crate::{
    fps_capture::Capture,
    frame, platform,
    storage::Store,
    timeline::{self, Timeline},
};
use serde_json::json;
use stari_protocol::wire::{self as w, request, response};
use std::{
    collections::{BTreeMap, HashMap},
    sync::Arc,
    time::{Duration, Instant},
};
use tokio::{
    io::{AsyncRead, AsyncWrite},
    sync::{Mutex, mpsc, watch},
};

type Shared = Arc<Mutex<Service>>;
struct User {
    revision: u64,
    config: w::Configuration,
    config_checkpoint: Option<w::Configuration>,
    config_notice: String,
    samples: BTreeMap<String, w::Sample>,
    host: Option<(u64, Instant, w::HostReport)>,
    foreground_generation: u64,
    layout_preview: Option<(u64, w::LayoutPreview)>,
    last_sampled: HashMap<String, Instant>,
    fps_requested: bool,
    layer_fps: Option<(Foreground, w::Sample)>,
    capture: Capture,
    capture_change: Arc<Mutex<()>>,
    capture_layer_fps: Option<(u64, Foreground, w::Sample)>,
    timeline: TimelineState,
}
impl User {
    fn configured_period(&self, metric: &str) -> u32 {
        self.config
            .items
            .iter()
            .find(|item| item.id == metric)
            .map_or(stari_core::DEFAULT_INTERVAL_MS, |item| item.interval_ms)
    }
}
#[derive(Default)]
struct TimelineState {
    costs: crate::timing::Costs,
    next_summary: u64,
    frequent_summaries_until: u64,
    next_detail: u64,
    quality: HashMap<String, (String, i32, u64)>,
    diagnostic_samples: BTreeMap<String, w::Sample>,
}
struct Peer {
    user: u32,
    system_ui: bool,
    demands: Vec<w::Demand>,
    observe_samples: bool,
    lease: Instant,
    out: mpsc::Sender<w::Response>,
    telemetry: watch::Sender<Option<w::Telemetry>>,
    layout: watch::Sender<Option<w::LayoutPreview>>,
}
impl Peer {
    fn sample_period(&self, user: &User, metric: &str, now: Instant) -> u32 {
        if self.lease > now
            && let Some(demand) = self
                .demands
                .iter()
                .find(|demand| demand.metric_id == metric)
        {
            return demand.interval_ms;
        }
        user.configured_period(metric)
    }
}
pub struct Service {
    store: Store,
    users: HashMap<u32, User>,
    peers: HashMap<u64, Peer>,
    capabilities: Vec<w::Capability>,
    session: String,
    serial: u64,
    sequence: u64,
    sampler_wakeup: watch::Sender<()>,
    // Serialize persistence/CAS; sampling and readers do not acquire this gate.
    commit: Arc<Mutex<()>>,
    timeline: Timeline,
}
impl Service {
    #[cfg(any(target_os = "android", test))]
    pub(crate) fn capture_for_export(
        &self,
        user: u32,
        started: u64,
    ) -> Option<(w::FpsCapture, Vec<Arc<w::FpsCapturePoint>>)> {
        let capture = &self.users.get(&user)?.capture;
        (capture.started() == started && !capture.is_detailed()).then(|| capture.export_snapshot())
    }

    pub fn new(store: Store, capabilities: Vec<w::Capability>) -> Self {
        let timeline = Timeline::new(store.0.clone());
        Self {
            store,
            users: HashMap::new(),
            peers: HashMap::new(),
            capabilities,
            session: platform::session(),
            serial: 0,
            sequence: 0,
            sampler_wakeup: watch::channel(()).0,
            commit: Arc::new(Mutex::new(())),
            timeline,
        }
    }
    fn state(&self, user: u32, key: u64, id: u64) -> w::Response {
        let peer = self.peers.get(&key);
        let u = &self.users[&user];
        let now = platform::boottime_ms();
        let now_instant = Instant::now();
        let fps_capture_active = u.capture.active(now);
        let samples = u
            .samples
            .values()
            .cloned()
            .map(|mut s| {
                let period = peer.map_or_else(
                    || u.configured_period(&s.metric_id),
                    |peer| peer.sample_period(u, &s.metric_id, now_instant),
                );
                s.valid_through_boottime_ms = Some(fps::valid_through(&s, period));
                if s.quality == w::Quality::Valid as i32 && sample_expired(&s, period, now) {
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
            if u.capture.generation(now).is_none() {
                h.capture_task_fps = None;
                h.capture_screen_fps = None;
                h.capture_display_fps = None;
            }
            h
        });
        let mut capabilities = self.capabilities.clone();
        if let Some(capability) = capabilities.iter_mut().find(|c| c.metric_id == "fps") {
            let fps = u.samples.get("fps");
            let period = fps_interval_ms(u);
            capability.available = fps.is_some_and(|sample| {
                sample.quality == w::Quality::Valid as i32 && !sample_expired(sample, period, now)
            });
            capability.source = fps.filter(|s| !s.source.is_empty()).map_or_else(
                || {
                    if u.config.fps_source.is_empty() {
                        "auto".into()
                    } else {
                        u.config.fps_source.clone()
                    }
                },
                |s| s.source.clone(),
            );
            capability.detail =
                fps.map_or_else(|| "No active FPS sample".into(), |s| s.detail.clone());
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
                host_report,
                host_fps_requested: self.fps_requested(user),
                // Older SystemUI hosts treat unknown recording modes as an all-source capture.
                fps_capture_active: fps_capture_active
                    && !(peer.is_some_and(|p| p.system_ui) && u.capture.passive(now)),
                config_notice: u.config_notice.clone(),
                config_checkpoint_available: u.config_checkpoint.is_some(),
                fps_capture_deadline_boottime_ms: u.capture.deadline(now),
                detailed_capture: fps_capture_active && u.capture.is_detailed(),
                capture_content: u.capture.content() as i32,
                sampling_costs: if peer.is_some_and(|p| p.system_ui) {
                    Vec::new()
                } else {
                    u.timeline.costs.snapshot(now)
                },
            }),
        )
    }
    fn broadcast_state(&mut self, user: u32) {
        // A peer that cannot drain control messages is disconnected; telemetry is latest-only.
        let closed: Vec<_> = self
            .peers
            .iter()
            .filter(|(_, peer)| peer.user == user)
            .filter_map(|(&key, peer)| {
                peer.out
                    .try_send(self.state(user, key, 0))
                    .is_err()
                    .then_some(key)
            })
            .collect();
        for key in closed {
            self.peers.remove(&key);
        }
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
        self.fps_requested_at(user, Instant::now())
    }
    fn fps_requested_at(&self, user: u32, now: Instant) -> bool {
        self.peers.values().any(|p| {
            p.user == user && p.lease > now && p.demands.iter().any(|d| d.metric_id == "fps")
        })
    }
    fn notify_fps_demand(&mut self) {
        let now = Instant::now();
        let changed: Vec<_> = self
            .users
            .iter()
            .filter_map(|(&id, u)| {
                let requested = self.fps_requested_at(id, now);
                (u.fps_requested != requested).then_some((id, requested))
            })
            .collect();
        for (user, requested) in changed {
            let u = self.users.get_mut(&user).unwrap();
            u.fps_requested = requested;
            if !requested {
                u.samples.remove("fps");
                u.last_sampled.remove("fps");
                u.layer_fps = None;
                for peer in self.peers.values().filter(|peer| peer.user == user) {
                    peer.telemetry.send_replace(None);
                }
            }
            self.broadcast_state(user);
        }
    }

    fn expire_captures(&mut self, now: u64) {
        let expired: Vec<_> = self
            .users
            .iter_mut()
            .filter_map(|(&user, state)| state.capture.expire(now).then_some(user))
            .collect();
        for user in expired {
            if self.users[&user].capture.is_detailed() {
                self.users
                    .get_mut(&user)
                    .unwrap()
                    .timeline
                    .diagnostic_samples
                    .clear();
                self.timeline
                    .record(user, "recording_stopped", json!({"reason": "deadline"}));
                self.timeline
                    .stop(user, self.users[&user].capture.started(), "deadline");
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

// Role comes from the authenticated transport (Binder/PackageManager on Android),
// with the same role rules for every protocol message.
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
    let valid = matches!(&hello.body, Some(request::Body::Hello(h)) if h.protocol_version == stari_protocol::VERSION);
    if !valid || hello.id == 0 {
        let _ = frame::write(
            &mut output,
            &failure(
                hello.id,
                "PROTOCOL_VERSION",
                format!(
                    "Hello protocol version {} required",
                    stari_protocol::VERSION
                ),
                0,
            ),
        )
        .await;
        return;
    }
    let user = uid / 100_000;
    if let Err(error) = settings::load_user(&shared, user).await {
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
                observe_samples: false,
                demands: Vec::new(),
                lease: Instant::now(),
                out: out.clone(),
                telemetry,
                layout,
            },
        );
        let _ = out.try_send(service.state(user, key, hello.id));
        service.timeline.record(
            user,
            "peer_connected",
            json!({
                "component": if system_ui { "systemui" } else { "app" },
                "session": service.session, "revision": service.users[&user].revision,
            }),
        );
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
    let current = service.users.get_mut(&user).unwrap();
    let host_disconnected = current
        .host
        .as_ref()
        .is_some_and(|(owner, _, _)| *owner == key);
    if host_disconnected {
        current.host = None;
        current.layer_fps = None;
        current.capture_layer_fps = None;
        if current.samples.get("fps").is_some_and(|s| {
            s.source.starts_with("framework.task")
                || s.source.starts_with("mtk.fpsgo")
                || screen_fps_source(&s.source)
                || s.source.starts_with("surfaceflinger.")
        }) {
            current.samples.remove("fps");
            current.last_sampled.remove("fps");
            for peer in service.peers.values().filter(|p| p.user == user) {
                peer.telemetry.send_replace(None);
            }
        }
    }
    service.timeline.record(
        user,
        "peer_disconnected",
        json!({
            "component": if system_ui { "systemui" } else { "app" },
            "session": service.session, "revision": service.users[&user].revision,
        }),
    );
    service.notify_fps_demand();
    service.sampler_wakeup.send_replace(());
    if host_disconnected {
        service.broadcast_state(user);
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
        Some(
            body @ (request::Body::SetConfig(_)
            | request::Body::ResetConfig(_)
            | request::Body::ImportConfig(_)
            | request::Body::ExportConfig(_)
            | request::Body::RestoreConfig(_)),
        ) => {
            if system_ui {
                return failure(
                    id,
                    "FORBIDDEN",
                    "Only the app can manage settings",
                    revision,
                );
            }
            settings::handle(
                shared,
                key,
                user,
                id,
                revision,
                request.expected_revision,
                body,
            )
            .await
        }
        Some(request::Body::GetState(_)) => shared.lock().await.state(user, key, id),
        Some(request::Body::Subscribe(subscription)) => {
            if subscription.demands.len() > stari_core::metric_ids().len()
                || subscription.demands.iter().any(|d| {
                    !stari_core::metric_ids().contains(&d.metric_id.as_str())
                        || !(250..=60_000).contains(&d.interval_ms)
                })
            {
                return failure(id, "VALIDATION", "Invalid subscription", revision);
            }
            let mut service = shared.lock().await;
            if let Some(peer) = service.peers.get_mut(&key) {
                let observe = !system_ui && subscription.active && subscription.observe_samples;
                let demands = if subscription.active {
                    subscription.demands
                } else {
                    Vec::new()
                };
                if peer.demands != demands || peer.observe_samples != observe {
                    peer.telemetry.send_replace(None);
                    peer.demands = demands;
                    peer.observe_samples = observe;
                }
                peer.lease = Instant::now()
                    + Duration::from_millis(u64::from(subscription.lease_ms.clamp(1000, 30_000)));
                service.sampler_wakeup.send_replace(());
            }
            service.notify_fps_demand();
            service.state(user, key, id)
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
                if w::PanelScene::try_from(preview.scene).is_err() {
                    return failure(id, "VALIDATION", "Unknown panel scene", current.revision);
                }
                if preview.revision != current.revision {
                    return failure(id, "REVISION_CONFLICT", "Layout changed", current.revision);
                }
                if let Err(error) = stari_core::validate_display_profile(profile) {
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
        Some(request::Body::FpsSummary(_)) => {
            if system_ui {
                return failure(
                    id,
                    "FORBIDDEN",
                    "Only the app can access FPS captures",
                    revision,
                );
            }
            let mut service = shared.lock().await;
            service.expire_captures(platform::boottime_ms());
            let capture = &service.users[&user].capture;
            let offset = match request.capture_cursor {
                None => 0,
                Some(cursor) if cursor.started_boottime_ms == capture.started() => {
                    cursor.offset as usize
                }
                Some(_) => return failure(id, "CAPTURE_CHANGED", "帧率记录已切换", revision),
            };
            reply(id, response::Body::FpsSummary(capture.summary_page(offset)))
        }
        Some(request::Body::FpsCapture(action)) => {
            if system_ui {
                return failure(
                    id,
                    "FORBIDDEN",
                    "Only the app can access FPS captures",
                    revision,
                );
            }
            // A file operation can wait for the writer without holding up telemetry.
            let _guard = if action == w::FpsCaptureAction::FpsCaptureGet as i32 {
                None
            } else {
                let change = shared.lock().await.users[&user].capture_change.clone();
                Some(change.lock_owned().await)
            };
            let mut service = shared.lock().await;
            let now = platform::boottime_ms();
            service.expire_captures(now);
            let current = service.users.get_mut(&user).unwrap();
            let capture = &mut current.capture;
            let changed = match w::FpsCaptureAction::try_from(action) {
                Ok(
                    start @ (w::FpsCaptureAction::FpsCaptureStart
                    | w::FpsCaptureAction::FpsCaptureStartDetailed),
                ) => {
                    let Some(options) = request
                        .capture_options
                        .filter(|options| options.duration_seconds > 0)
                    else {
                        return failure(
                            id,
                            "VALIDATION",
                            "Recording duration is required",
                            revision,
                        );
                    };
                    let Some(next) = capture.next_run(
                        now,
                        start == w::FpsCaptureAction::FpsCaptureStartDetailed,
                        options,
                    ) else {
                        return reply(id, response::Body::FpsCapture(capture.snapshot()));
                    };
                    if next.is_detailed() {
                        let ready = service.timeline.start(
                            user,
                            next.started(),
                            next.deadline(now),
                            next.content(),
                        );
                        drop(service);
                        let written = ready
                            .await
                            .map_err(std::io::Error::other)
                            .and_then(std::convert::identity);
                        if let Err(error) = written {
                            return failure(
                                id,
                                "STORAGE",
                                format!("无法创建详细记录：{error}"),
                                revision,
                            );
                        }
                        service = shared.lock().await;
                    }
                    service.users.get_mut(&user).unwrap().capture = next;
                    true
                }
                Ok(w::FpsCaptureAction::FpsCaptureStop) => capture.stop(now),
                Ok(w::FpsCaptureAction::FpsCaptureGet) => false,
                _ => return failure(id, "VALIDATION", "Unknown FPS capture action", revision),
            };
            let current = service.users.get_mut(&user).unwrap();
            let snapshot = current.capture.snapshot();
            if changed {
                current.capture_layer_fps = None;
                if snapshot.detailed {
                    current.timeline.diagnostic_samples.clear();
                    if snapshot.active {
                        current.timeline.next_detail = 0;
                        service.timeline.record(
                            user,
                            "recording_started",
                            json!({
                                "deadline_ms": snapshot.deadline_boottime_ms, "mode": "detailed",
                                "content": snapshot.content().as_str_name(),
                            }),
                        );
                    } else {
                        service.timeline.record(
                            user,
                            "recording_stopped",
                            json!({"reason": "manual"}),
                        );
                        service
                            .timeline
                            .stop(user, snapshot.started_boottime_ms, "manual");
                    }
                }
                service.broadcast_state(user);
                service.sampler_wakeup.send_replace(());
            }
            if snapshot.detailed && !snapshot.active {
                // The app reads the recording from a separate thread as soon as it has this snapshot.
                let flushed = service.timeline.flush();
                drop(service);
                if flushed.await.is_err() {
                    return failure(id, "TIMELINE_WRITE", "详细记录写入线程已退出", revision);
                }
            }
            reply(id, response::Body::FpsCapture(snapshot))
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
            if report.detail.len() > 4096
                || report.mode.len() > 32
                || report.version.len() > 64
                || report.reload_token.len() > 36
            {
                return failure(id, "VALIDATION", "Oversized host report", revision);
            }
            if report.foreground.as_ref().is_some_and(|task| {
                task.activity.len() > 320
                    || (!task.package_name.is_empty() && !valid_package(&task.package_name))
            }) {
                return failure(id, "VALIDATION", "Invalid foreground package", revision);
            }
            if report.display.as_ref().is_some_and(|display| {
                [&display.expected_items, &display.displayed_items]
                    .into_iter()
                    .any(|items| {
                        items.len() > stari_core::metric_ids().len()
                            || items
                                .iter()
                                .any(|item| !stari_core::metric_ids().contains(&item.as_str()))
                    })
            }) {
                return failure(id, "VALIDATION", "Invalid display metrics", revision);
            }
            report.boottime_ms = platform::boottime_ms();
            report.fps = report
                .fps
                .take()
                .map(|fps| checked_host_fps(fps, report.boottime_ms));
            let mut service = shared.lock().await;
            let current = service.users.get_mut(&user).unwrap();
            if current.capture.generation(report.boottime_ms).is_some() {
                report.capture_task_fps = capture_host_fps(
                    report.capture_task_fps.take(),
                    report.boottime_ms,
                    "framework.task",
                );
                report.capture_screen_fps = capture_host_fps(
                    report.capture_screen_fps.take(),
                    report.boottime_ms,
                    "panel:",
                );
                report.capture_display_fps = report.capture_display_fps.take().filter(|sample| {
                    valid_fps_shape(sample) && sample.boottime_ms <= report.boottime_ms
                });
            } else {
                report.capture_task_fps = None;
                report.capture_screen_fps = None;
                report.capture_display_fps = None;
            }
            let old_target = foreground_task(current, report.boottime_ms);
            let new_target = foreground_from_report(
                key,
                current.foreground_generation,
                &report,
                report.boottime_ms,
            );
            let target_changed = old_target != new_target;
            if target_changed {
                current.foreground_generation += 1;
                current.layer_fps = None;
                current.capture_layer_fps = None;
                if current.config.fps_source != "panel" {
                    current.samples.remove("fps");
                    // A task callback spans its activities. The sampled layer does not.
                    if matches!(current.config.fps_source.as_str(), "" | "task")
                        && old_target
                            .as_ref()
                            .zip(new_target.as_ref())
                            .is_some_and(|(old, new)| old.same_task(new))
                        && let Some(fps) = report.fps.as_ref().filter(|sample| {
                            sample.quality == w::Quality::Valid as i32
                                && task_identity(&sample.source)
                                    == reported_task(&report, report.boottime_ms)
                                && !sample_expired(sample, 1_000, report.boottime_ms)
                        })
                    {
                        current.samples.insert("fps".into(), fps.clone());
                    }
                    current.last_sampled.remove("fps");
                }
            }
            let previous = current.host.as_ref().map(|(_, _, report)| report);
            let event = (target_changed || display_changed(previous, &report)).then(|| {
                let display = report.display.as_ref().map(|display| json!({
                    "revision": display.applied_revision, "charging": display.charging,
                    "interactive": display.interactive, "landscape": display.landscape,
                    "expected_items": display.expected_items, "displayed_items": display.displayed_items,
                    "fps": display.displayed_fps.as_ref().map(|sample| timeline::reading(sample, false)),
                }));
                json!({
                        "attached": report.attached, "mode": report.mode, "reason": report.detail,
                        "version": report.version, "display": display, "revision": current.revision,
                        "foreground_generation": current.foreground_generation,
                })
            });
            current.host = Some((key, Instant::now(), report.clone()));
            if let Some(event) = event {
                service.timeline.record(user, "display", event);
            }
            if target_changed && service.users[&user].config.fps_source != "panel" {
                for peer in service.peers.values().filter(|p| p.user == user) {
                    peer.telemetry.send_replace(None);
                }
                service.broadcast_state(user);
            }
            if target_changed {
                service.sampler_wakeup.send_replace(());
            }
            for peer in service
                .peers
                .values()
                .filter(|p| p.user == user && !p.system_ui)
            {
                let _ = peer
                    .out
                    .try_send(reply(0, response::Body::HostReport(report.clone())));
            }
            reply(id, response::Body::HostReport(report))
        }
        _ => failure(id, "REQUEST", "Unknown or repeated Hello request", revision),
    }
}

fn display_changed(previous: Option<&w::HostReport>, next: &w::HostReport) -> bool {
    let Some(previous) = previous else {
        return true;
    };
    if previous.attached != next.attached
        || previous.mode != next.mode
        || previous.detail != next.detail
        || previous.version != next.version
    {
        return true;
    }
    match (&previous.display, &next.display) {
        (Some(old), Some(new)) => {
            old.applied_revision != new.applied_revision
                || old.charging != new.charging
                || old.interactive != new.interactive
                || old.landscape != new.landscape
                || old.expected_items != new.expected_items
                || old.displayed_items != new.displayed_items
        }
        (None, None) => false,
        _ => true,
    }
}

mod fps;
mod sampler;
mod settings;

use fps::{
    Foreground, capture_host_fps, checked_host_fps, foreground_from_report, foreground_task,
    fps_interval_ms, reported_task, sample_expired, screen_fps_source, task_identity,
    valid_fps_shape, valid_package,
};
pub use sampler::start_sampler;

#[cfg(test)]
mod tests {
    use super::fps::{FpsKernelCandidates, fps_status, prefer_task_fps, valid_fps};
    use super::sampler::{Finished, dispatch, due_jobs, publish_samples};
    use super::*;

    #[test]
    fn expiry_matches_android_at_interval_boundaries() {
        let mut sample = w::Sample {
            metric_id: "gpu".into(),
            boottime_ms: 100_000,
            ..Default::default()
        };
        assert!(!sample_expired(&sample, 1_000, 105_000));
        assert!(sample_expired(&sample, 1_000, 105_001));
        assert!(!sample_expired(&sample, 4_000, 112_000));
        assert!(sample_expired(&sample, 1_000, 99_999));
        sample.metric_id = "fps".into();
        assert!(!sample_expired(&sample, 1_000, 103_000));
        assert!(sample_expired(&sample, 1_000, 103_001));
        assert!(!sample_expired(&sample, 10_000, 112_000));
        assert!(sample_expired(&sample, 10_000, 112_001));
    }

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
        assert_eq!(
            checked_host_fps(sample.clone(), now).quality,
            w::Quality::Stale as i32
        );
        sample.boottime_ms = now + 1;
        assert!(!valid_fps(&sample, now));
        sample.boottime_ms = now;
        sample.value = f64::NAN;
        assert!(!valid_fps(&sample, now));
    }

    #[test]
    fn a_verified_foreground_outlives_an_idle_tasks_last_frame() {
        let now = 20_000;
        let mut report = w::HostReport {
            fps: Some(w::Sample {
                source: "framework.task:42:io.stari.monitor.rs".into(),
                boottime_ms: now - 7_000,
                ..Default::default()
            }),
            foreground: Some(w::ForegroundTask {
                task_id: 42,
                package_name: "io.stari.monitor.rs".into(),
                boottime_ms: now,
                ..Default::default()
            }),
            ..Default::default()
        };
        assert_eq!(
            reported_task(&report, now),
            Some((42, "io.stari.monitor.rs"))
        );
        assert_eq!(reported_task(&report, now + 6_001), None);
        report.fps.as_mut().unwrap().boottime_ms = now;
        report.foreground = Some(Default::default());
        assert_eq!(reported_task(&report, now), None);
        report.foreground = None;
        assert_eq!(reported_task(&report, now), None);
    }

    #[tokio::test]
    async fn interval_change_and_unread_telemetry_use_current_subscription() {
        let shared = Arc::new(Mutex::new(Service::new(
            Store(std::env::temp_dir().join("stari-test-telemetry")),
            vec![],
        )));
        settings::load_user(&shared, 0).await.unwrap();
        let mut service = shared.lock().await;
        let now = Instant::now();
        let (out, _controls) = mpsc::channel(1);
        let (telemetry, live) = watch::channel(None);
        let (layout, _layouts) = watch::channel(None);
        let demand = |metric_id: &str, interval_ms| w::Demand {
            metric_id: metric_id.into(),
            interval_ms,
        };
        service.peers.insert(
            1,
            Peer {
                user: 0,
                system_ui: false,
                observe_samples: false,
                demands: vec![demand("cpu", 60_000), demand("gpu", 60_000)],
                lease: now + Duration::from_secs(30),
                out,
                telemetry,
                layout,
            },
        );
        let (telemetry, observer) = watch::channel(None);
        service.peers.insert(
            2,
            Peer {
                user: 0,
                system_ui: false,
                observe_samples: true,
                demands: Vec::new(),
                lease: now + Duration::from_secs(30),
                out: mpsc::channel(1).0,
                telemetry,
                layout: watch::channel(None).0,
            },
        );
        let mut pending = due_jobs(&service, now);
        assert_eq!(pending[0].ids, ["cpu", "gpu"]);
        let (unavailable_worker, _unavailable_receiver) = std::sync::mpsc::sync_channel(0);
        assert!(!dispatch(&mut service, &unavailable_worker, &mut pending));
        assert!(service.users[&0].last_sampled.is_empty());
        pending = due_jobs(&service, now);
        let (worker, receiver) = std::sync::mpsc::sync_channel(1);
        assert!(dispatch(&mut service, &worker, &mut pending));
        assert!(receiver.try_recv().is_ok());
        let later = now + Duration::from_millis(500);
        assert!(due_jobs(&service, later).is_empty());
        service.peers.get_mut(&1).unwrap().demands[0].interval_ms = 250;
        let mut pending = due_jobs(&service, later);
        assert_eq!(pending[0].ids, ["cpu"]);
        service.peers.get_mut(&1).unwrap().demands[0].interval_ms = 60_000;
        assert!(!dispatch(&mut service, &worker, &mut pending));
        assert!(receiver.try_recv().is_err());

        let stamp = platform::boottime_ms();
        let sample = |metric_id: &str| w::Sample {
            metric_id: metric_id.into(),
            boottime_ms: stamp,
            quality: w::Quality::Valid as i32,
            ..Default::default()
        };
        for samples in [vec![sample("cpu"), sample("ram")], vec![sample("gpu")]] {
            let inputs = (&service.users[&0].config).into();
            publish_samples(
                &mut service,
                Finished {
                    timing: None,
                    detail_started: None,
                    user: 0,
                    inputs,
                    samples,
                    foreground: None,
                    capture: None,
                },
                later,
            );
        }
        let latest = live.borrow();
        assert!(
            latest
                .as_ref()
                .unwrap()
                .samples
                .iter()
                .map(|s| s.metric_id.as_str())
                .eq(["cpu", "gpu"])
        );
        let observed = observer.borrow();
        assert!(
            observed
                .as_ref()
                .unwrap()
                .samples
                .iter()
                .map(|s| s.metric_id.as_str())
                .eq(["cpu", "gpu"])
        );
        for (key, push) in [(1, &*latest), (2, &*observed)] {
            let response::Body::State(snapshot) = service.state(0, key, 1).body.unwrap() else {
                unreachable!();
            };
            let expected = if key == 1 {
                stamp + 180_000
            } else {
                stamp + (u64::from(service.users[&0].configured_period("cpu")) * 3).max(5_000)
            };
            for samples in [&snapshot.samples, &push.as_ref().unwrap().samples] {
                let cpu = samples
                    .iter()
                    .find(|sample| sample.metric_id == "cpu")
                    .unwrap();
                assert_eq!(cpu.valid_through_boottime_ms, Some(expected));
            }
        }
        service.peers.remove(&1);
        assert!(due_jobs(&service, later).is_empty());
    }

    #[tokio::test]
    async fn saving_settings_resamples_only_changed_inputs() {
        let path =
            std::env::temp_dir().join(format!("stari-setting-sampling-{}", std::process::id()));
        let store = Store::initialize(path.clone()).unwrap();
        let shared = Arc::new(Mutex::new(Service::new(store, vec![])));
        settings::load_user(&shared, 0).await.unwrap();
        let now = Instant::now();
        let (out, _control) = mpsc::channel(1);
        let (inputs, config) = {
            let mut service = shared.lock().await;
            let current = service.users.get_mut(&0).unwrap();
            current
                .last_sampled
                .extend([("cpu".into(), now), ("gpu".into(), now)]);
            let inputs = (&current.config).into();
            let mut config = current.config.clone();
            config.bold = !config.bold;
            config.gpu_profile = "qualcomm".into();
            service.peers.insert(
                1,
                Peer {
                    user: 0,
                    system_ui: false,
                    observe_samples: false,
                    demands: ["cpu", "gpu"]
                        .map(|id| w::Demand {
                            metric_id: id.into(),
                            interval_ms: 60_000,
                        })
                        .into(),
                    lease: now + Duration::from_secs(30),
                    out,
                    telemetry: watch::channel(None).0,
                    layout: watch::channel(None).0,
                },
            );
            (inputs, config)
        };
        let saved = settings::handle(
            &shared,
            1,
            0,
            1,
            0,
            Some(0),
            request::Body::SetConfig(w::ConfigChange {
                expected_revision: 0,
                config: Some(config),
            }),
        )
        .await;
        assert!(
            matches!(&saved.body, Some(response::Body::State(state)) if state.revision == 1),
            "settings response: {:?}",
            saved.body
        );
        let mut service = shared.lock().await;
        let due = due_jobs(&service, Instant::now());
        let ids: Vec<_> = due.into_iter().flat_map(|job| job.ids).collect();
        assert_eq!(ids, ["gpu"]);
        publish_samples(
            &mut service,
            Finished {
                timing: None,
                user: 0,
                inputs,
                foreground: None,
                capture: None,
                detail_started: None,
                samples: ["cpu", "gpu"]
                    .map(|id| w::Sample {
                        metric_id: id.into(),
                        quality: w::Quality::Valid as i32,
                        ..Default::default()
                    })
                    .into(),
            },
            Instant::now(),
        );
        assert!(service.users[&0].samples.contains_key("cpu"));
        assert!(!service.users[&0].samples.contains_key("gpu"));
        drop(service);
        drop(shared);
        std::fs::remove_dir_all(path).unwrap();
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
                    config_checkpoint: None,
                    config_notice: String::new(),
                    samples: BTreeMap::new(),
                    host: None,
                    foreground_generation: 0,
                    layout_preview: None,
                    last_sampled: HashMap::new(),
                    fps_requested: false,
                    layer_fps: None,
                    capture: Capture::default(),
                    capture_change: Default::default(),
                    capture_layer_fps: None,
                    timeline: Default::default(),
                },
            );
            s.peers.insert(
                1,
                Peer {
                    user: 0,
                    system_ui: true,
                    observe_samples: false,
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
        let task = tokio::spawn(sampler::schedule(shared.clone(), jobs, results));
        tokio::time::sleep(Duration::from_millis(150)).await;
        assert!(input.try_recv().is_err());
        assert!(!shared.lock().await.fps_requested(0));
        let demands = shared.lock().await.peers[&1].demands.clone();
        let subscribe = |demands| w::Request {
            id: 1,
            body: Some(request::Body::Subscribe(w::Subscription {
                demands,
                active: true,
                lease_ms: 10_000,
                observe_samples: false,
            })),
            expected_revision: None,
            capture_options: None,
            capture_cursor: None,
        };
        assert!(matches!(
            handle(1, subscribe(demands.clone()), &shared).await.body,
            Some(response::Body::State(_))
        ));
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
                timing: None,
                detail_started: None,
                user: 0,
                inputs: job.inputs,
                samples: vec![w::Sample {
                    metric_id: "cpu".into(),
                    ..Default::default()
                }],
                foreground: None,
                capture: None,
            })
            .await
            .unwrap();
        tokio::time::sleep(Duration::from_millis(150)).await;
        assert!(!shared.lock().await.users[&0].fps_requested);
        assert!(input.try_recv().is_err());
        {
            let state = shared.lock().await;
            assert!(!state.users[&0].samples.contains_key("cpu"));
            assert!(!state.users[&0].last_sampled.contains_key("cpu"));
        }
        let mut demands = demands;
        demands[0].interval_ms = 60_000;
        handle(1, subscribe(demands), &shared).await;
        let resumed_job = tokio::time::timeout(Duration::from_secs(2), async {
            loop {
                if let Ok(job) = input.try_recv() {
                    break job;
                }
                tokio::time::sleep(Duration::from_millis(10)).await;
            }
        })
        .await
        .unwrap();
        assert!(resumed_job.ids.iter().any(|id| id == "cpu"));
        task.abort();
    }

    async fn exchange(
        client: &mut tokio::io::DuplexStream,
        id: u64,
        body: request::Body,
    ) -> w::Response {
        let capture_options = matches!(&body, request::Body::FpsCapture(action) if *action == w::FpsCaptureAction::FpsCaptureStart as i32)
            .then_some(w::CaptureOptions {
                duration_seconds: 30,
                content: w::CaptureContent::CaptureFpsOnly as i32,
            });
        frame::write(
            client,
            &w::Request {
                id,
                body: Some(body),
                expected_revision: None,
                capture_options,
                capture_cursor: None,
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

    #[tokio::test]
    async fn returning_to_a_task_does_not_reuse_its_previous_sampling_context() {
        let dir = std::env::temp_dir().join(format!("stari-task-switch-{}", std::process::id()));
        let shared = Arc::new(Mutex::new(Service::new(Store(dir), vec![])));
        settings::load_user(&shared, 0).await.unwrap();
        let (out, _controls) = mpsc::channel(16);
        let (telemetry, _live) = watch::channel(None);
        let (layout, _layouts) = watch::channel(None);
        shared.lock().await.peers.insert(
            1,
            Peer {
                user: 0,
                system_ui: true,
                observe_samples: false,
                demands: vec![],
                lease: Instant::now(),
                out,
                telemetry,
                layout,
            },
        );
        let report = |task_id, package_name: &str, transition_generation| w::Request {
            id: 1,
            body: Some(request::Body::HostReport(w::HostReport {
                foreground: Some(w::ForegroundTask {
                    task_id,
                    package_name: package_name.into(),
                    transition_generation,
                    boottime_ms: platform::boottime_ms().max(1),
                    ..Default::default()
                }),
                ..Default::default()
            })),
            ..Default::default()
        };
        // Desktop boot time is relative to the first call in this process.
        platform::boottime_ms();
        tokio::time::sleep(Duration::from_millis(2)).await;
        handle(1, report(7, "app.game", 1), &shared).await;
        let before =
            foreground_task(&shared.lock().await.users[&0], platform::boottime_ms()).unwrap();
        handle(1, report(7, "app.game", 1), &shared).await;
        assert!(
            foreground_task(&shared.lock().await.users[&0], platform::boottime_ms()).as_ref()
                == Some(&before)
        );
        handle(1, report(8, "app.other", 2), &shared).await;
        handle(1, report(7, "app.game", 3), &shared).await;
        let after =
            foreground_task(&shared.lock().await.users[&0], platform::boottime_ms()).unwrap();
        assert_eq!(before.package, after.package);
        assert!(before != after);
        handle(1, report(7, "app.game", 5), &shared).await;
        assert!(
            foreground_task(&shared.lock().await.users[&0], platform::boottime_ms()).as_ref()
                != Some(&after)
        );
    }

    #[tokio::test]
    async fn protocol_handshake_persistence_and_cas() {
        async fn save(
            client: &mut tokio::io::DuplexStream,
            id: u64,
            expected_revision: u64,
            config: w::Configuration,
        ) -> Option<response::Body> {
            exchange(
                client,
                id,
                request::Body::SetConfig(w::ConfigChange {
                    expected_revision,
                    config: Some(config),
                }),
            )
            .await
            .body
        }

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
            capture_options: None,
            capture_cursor: None,
            body: Some(request::Body::Hello(w::Hello {
                protocol_version: stari_protocol::VERSION,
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
        config.portrait_profile.as_mut().unwrap().offset_x_dp = 12;
        let Some(response::Body::State(state)) = save(&mut client, 2, 0, config.clone()).await
        else {
            panic!("Layout save failed");
        };
        assert_eq!(state.revision, 1);
        assert_eq!(state.samples.len(), 3);
        assert!(
            matches!(save(&mut client, 3, 0, config.clone()).await, Some(response::Body::Error(w::Failure { code, .. })) if code == "REVISION_CONFLICT")
        );
        config.gpu_profile = "mtk".into();
        config.power_multiplier = 1.25;
        let Some(response::Body::State(state)) = save(&mut client, 4, 1, config).await else {
            panic!("Calibration save failed");
        };
        assert_eq!(state.samples.len(), 1);
        assert_eq!(state.samples[0].metric_id, "cpu");
        assert_eq!(Store(dir.clone()).load(0).unwrap().0, 2);
        drop(client);
        task.await.unwrap();
        drop(shared);
        std::fs::remove_dir_all(dir).unwrap();
    }
    #[tokio::test]
    async fn transport_uid_controls_user_and_host_privileges() {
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
            assert!(
                exchange(
                    &mut client,
                    1,
                    request::Body::Hello(w::Hello {
                        protocol_version: stari_protocol::VERSION,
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
        let mut host_config = stari_core::default_config();
        host_config.portrait_profile.as_mut().unwrap().offset_x_dp = 17;
        let host_backup = stari_core::export_config(&host_config).unwrap();
        for (index, action) in [
            request::Body::SetConfig(w::ConfigChange {
                expected_revision: 0,
                config: Some(host_config),
            }),
            request::Body::ResetConfig(true),
            request::Body::ImportConfig(host_backup),
            request::Body::ExportConfig(true),
            request::Body::RestoreConfig(true),
        ]
        .into_iter()
        .enumerate()
        {
            let result = exchange(&mut clients[2], 20 + index as u64, action).await;
            assert!(matches!(
                result.body,
                Some(response::Body::Error(w::Failure { code, current_revision: 0, .. }))
                    if code == "FORBIDDEN"
            ));
        }
        assert!(matches!(
            exchange(&mut clients[0], 20, request::Body::ExportConfig(true))
                .await
                .body,
            Some(response::Body::ExportedConfig(_))
        ));
        let capture_action = |action: w::FpsCaptureAction| request::Body::FpsCapture(action as i32);
        let start = capture_action(w::FpsCaptureAction::FpsCaptureStart);
        let denied = exchange(&mut clients[2], 10, start.clone()).await;
        assert!(
            matches!(denied.body, Some(response::Body::Error(w::Failure { code, .. })) if code == "FORBIDDEN")
        );
        assert!(matches!(
            exchange(&mut clients[0], 10, start).await.body,
            Some(response::Body::FpsCapture(snapshot)) if snapshot.active
        ));
        let get = capture_action(w::FpsCaptureAction::FpsCaptureGet);
        assert!(matches!(
            exchange(&mut clients[1], 10, get.clone()).await.body,
            Some(response::Body::FpsCapture(snapshot)) if !snapshot.active && snapshot.deadline_boottime_ms == 0
        ));
        assert!(matches!(
            exchange(&mut clients[2], 11, request::Body::GetState(true)).await.body,
            Some(response::Body::State(state)) if state.fps_capture_active && !state.host_fps_requested
        ));
        {
            let mut service = shared.lock().await;
            let now = Instant::now();
            let mut due = due_jobs(&service, now);
            let (worker, input) = std::sync::mpsc::sync_channel(1);
            assert!(dispatch(&mut service, &worker, &mut due));
            let job = input.try_recv().unwrap();
            assert!(job.ids.is_empty());
            let generation = job.capture_generation.unwrap();
            let stamp = platform::boottime_ms();
            publish_samples(
                &mut service,
                Finished {
                    timing: None,
                    detail_started: None,
                    user: job.user,
                    inputs: job.inputs,
                    samples: vec![],
                    foreground: job.foreground,
                    capture: Some((
                        generation,
                        FpsKernelCandidates {
                            fpsgo: fps_status(
                                "mtk.fpsgo",
                                w::Quality::Unavailable,
                                "No foreground",
                                stamp,
                            ),
                            panel: fps_status("panel:node", w::Quality::Valid, "Panel", stamp),
                        },
                    )),
                },
                now,
            );
            assert!(!service.users[&0].samples.contains_key("fps"));
        }
        let stop = capture_action(w::FpsCaptureAction::FpsCaptureStop);
        assert!(matches!(
            exchange(&mut clients[0], 11, stop).await.body,
            Some(response::Body::FpsCapture(snapshot)) if !snapshot.active
        ));
        assert!(matches!(
            exchange(&mut clients[0], 12, get).await.body,
            Some(response::Body::FpsCapture(snapshot)) if !snapshot.active
        ));
        let app_key = {
            let service = shared.lock().await;
            *service
                .peers
                .iter()
                .find(|(_, peer)| !peer.system_ui && peer.user == 0)
                .unwrap()
                .0
        };
        let detailed = w::Request {
            body: Some(capture_action(w::FpsCaptureAction::FpsCaptureStartDetailed)),
            capture_options: Some(w::CaptureOptions {
                duration_seconds: 180,
                content: w::CaptureContent::CaptureHardwareOnly as i32,
            }),
            ..Default::default()
        };
        let blocked = dir.join("timeline-0-detail.tmp");
        std::fs::create_dir(&blocked).unwrap();
        let failed = handle(app_key, detailed.clone(), &shared).await;
        assert!(
            matches!(failed.body, Some(response::Body::Error(w::Failure { code, .. })) if code == "STORAGE")
        );
        let (previous, points) = {
            let service = shared.lock().await;
            let started = service.users[&0].capture.started();
            assert!(service.capture_for_export(1, started).is_none());
            service.capture_for_export(0, started).unwrap()
        };
        assert!(!previous.active && !previous.detailed && points.len() == 1);
        assert_eq!(points[0].candidates.len(), 5);
        assert!(points[0].selected.is_none());
        std::fs::remove_dir(blocked).unwrap();
        let configured = handle(app_key, detailed, &shared).await;
        assert!(
            matches!(configured.body, Some(response::Body::FpsCapture(snapshot))
            if snapshot.active && snapshot.detailed && snapshot.content() == w::CaptureContent::CaptureHardwareOnly
                && snapshot.deadline_boottime_ms - snapshot.started_boottime_ms == 180_000)
        );
        {
            let mut service = shared.lock().await;
            let jobs = due_jobs(&service, Instant::now());
            assert!(jobs.iter().any(|job| job.user == 0 && !job.ids.is_empty()));
            assert!(jobs.iter().all(|job| job.capture_generation.is_none()));
            let current = &service.users[&0];
            let started = current.capture.started();
            let inputs = (&current.config).into();
            publish_samples(
                &mut service,
                Finished {
                    timing: None,
                    user: 0,
                    inputs,
                    samples: vec![fps_status(
                        "panel:node",
                        w::Quality::Valid,
                        "Panel",
                        platform::boottime_ms(),
                    )],
                    foreground: None,
                    capture: None,
                    detail_started: Some(started),
                },
                Instant::now(),
            );
            assert_eq!(service.users[&0].timeline.next_detail, 0);
            let inputs = (&service.users[&0].config).into();
            publish_samples(
                &mut service,
                Finished {
                    timing: None,
                    user: 0,
                    inputs,
                    samples: vec![w::Sample {
                        metric_id: "cpu".into(),
                        ..Default::default()
                    }],
                    foreground: None,
                    capture: None,
                    detail_started: Some(started),
                },
                Instant::now(),
            );
            assert!(service.users[&0].timeline.next_detail > 0);
            let deadline = service.users[&0].capture.deadline(platform::boottime_ms());
            service.expire_captures(deadline);
            assert!(!service.users[&0].capture.snapshot().active);
        }
        assert!(matches!(
            exchange(&mut clients[0], 13, capture_action(w::FpsCaptureAction::FpsCaptureGet)).await.body,
            Some(response::Body::FpsCapture(snapshot)) if !snapshot.active && snapshot.detailed
        ));
        let timeline = std::fs::read_to_string(dir.join("timeline-0-detail.jsonl")).unwrap();
        assert!(
            timeline.contains("\"kind\":\"recording_stopped\"")
                && timeline.contains("\"reason\":\"deadline\"")
        );
        assert!(matches!(
            exchange(
                &mut clients[2],
                2,
                request::Body::HostReport(w::HostReport {
                    attached: true,
                    fps: Some(w::Sample {
                        metric_id: "fps".into(),
                        unit: "fps".into(),
                        quality: w::Quality::Valid as i32,
                        source: "unexpected.fps.source".into(),
                        value: 120.0,
                        ..Default::default()
                    }),
                    ..Default::default()
                }),
            )
            .await
            .body,
            Some(response::Body::HostReport(report)) if report.attached
                && report.fps.as_ref().is_some_and(|fps| fps.quality == w::Quality::Error as i32)
        ));
        // Passive recording must not trigger extra work on a pre-upgrade host.
        {
            let mut service = shared.lock().await;
            let stamp = platform::boottime_ms();
            let current = service.users.get_mut(&0).unwrap();
            current.capture = current
                .capture
                .next_run(
                    stamp,
                    true,
                    w::CaptureOptions {
                        content: w::CaptureContent::CapturePassive as i32,
                        duration_seconds: 60,
                    },
                )
                .unwrap();
            for (&key, peer) in &service.peers {
                if peer.user != 0 {
                    continue;
                }
                let Some(response::Body::State(state)) = service.state(0, key, 1).body else {
                    panic!()
                };
                assert_eq!(state.fps_capture_active, !peer.system_ui);
            }
            assert!(due_jobs(&service, Instant::now()).is_empty());
            service.users.get_mut(&0).unwrap().capture.stop(stamp + 1);
        }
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
        config.portrait_profile.as_mut().unwrap().offset_x_dp = 23;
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
        assert!(primary.host_report.is_some_and(|report| report.attached));
        assert_eq!(
            primary
                .config
                .unwrap()
                .portrait_profile
                .unwrap()
                .offset_x_dp,
            -5
        );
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
        drop(shared);
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[tokio::test]
    async fn non_hello_and_wrong_version_rejected() {
        for body in [
            request::Body::GetState(true),
            request::Body::Hello(w::Hello {
                protocol_version: 99,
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
                    capture_options: None,
                    capture_cursor: None,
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
