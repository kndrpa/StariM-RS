use std::{collections::HashMap, fmt::Write};

type Counters = HashMap<String, u64>;

fn package_in_layer(name: &str, package: &str) -> bool {
    name.match_indices(package).any(|(offset, _)| {
        let prefix = &name[..offset];
        let suffix = &name[offset + package.len()..];
        (prefix.is_empty() || prefix == "VRI-" || prefix.ends_with([' ', '[', '(']))
            && suffix.starts_with('/')
    })
}

fn activity_in_layer(name: &str, activity: &str) -> bool {
    if activity.is_empty() {
        return false;
    }
    name.match_indices(activity).any(|(offset, _)| {
        let prefix = &name[..offset];
        let suffix = &name[offset + activity.len()..];
        (prefix.is_empty() || prefix == "VRI-" || prefix.ends_with([' ', '[', '(']))
            && suffix
                .chars()
                .next()
                .is_none_or(|c| !c.is_ascii_alphanumeric() && !matches!(c, '_' | '$' | '.'))
    })
}

fn activity_matcher(activity: &str) -> impl Fn(&str) -> bool + '_ {
    let alternate_activity = activity.split_once('/').and_then(|(package, class)| {
        if class.starts_with('.') {
            Some(format!("{package}/{package}{class}"))
        } else {
            class
                .strip_prefix(package)
                .filter(|s| s.starts_with('.'))
                .map(|class| format!("{package}/{class}"))
        }
    });
    move |layer| {
        activity_in_layer(layer, activity)
            || alternate_activity
                .as_deref()
                .is_some_and(|name| activity_in_layer(layer, name))
    }
}

struct LayerCounter<'a> {
    name: &'a str,
    owner: &'a str,
    frames: u64,
}

pub struct LayerCounters<'a> {
    epoch: Option<u64>,
    layers: Vec<LayerCounter<'a>>,
}

impl<'a> LayerCounters<'a> {
    pub fn parse(dump: &'a str) -> Self {
        let mut snapshot = Self {
            epoch: None,
            layers: Vec::new(),
        };
        let (mut layer, mut owner, mut frames) = ("", "", None);
        for line in dump.lines().map(str::trim_start).chain(["layerName="]) {
            // Skip histogram buckets and fields unrelated to layer counters.
            if let Some(value) = field(line, "layerName") {
                if !layer.is_empty()
                    && let Some(frames) = frames
                {
                    snapshot.layers.push(LayerCounter {
                        name: layer,
                        owner,
                        frames,
                    });
                }
                (layer, owner, frames) = (value, "", None);
            } else if let Some(value) = field(line, "packageName") {
                owner = value;
            } else if !layer.is_empty()
                && frames.is_none()
                && let Some(value) = field(line, "totalFrames")
            {
                frames = value.split_whitespace().next().and_then(|v| v.parse().ok());
            } else if snapshot.epoch.is_none()
                && let Some(value) = field(line, "statsStart")
            {
                snapshot.epoch = value.parse().ok();
            }
        }
        snapshot
    }

    fn for_package(&self, package: &str) -> Counters {
        self.layers
            .iter()
            .filter(|layer| layer.owner == package || package_in_layer(layer.name, package))
            .map(|layer| (layer.name.to_owned(), layer.frames))
            .collect()
    }
}

fn field<'a>(line: &'a str, name: &str) -> Option<&'a str> {
    Some(
        line.strip_prefix(name)?
            .trim_start()
            .strip_prefix('=')?
            .trim(),
    )
}

struct Baseline {
    stamp: u64,
    epoch: Option<u64>,
    counters: Counters,
}

pub struct Reader {
    baseline: Option<Baseline>,
    previous: Option<Baseline>,
    max_window_ms: u64,
}

impl Default for Reader {
    fn default() -> Self {
        Self::with_max_window(3_000)
    }
}

#[derive(Debug)]
pub struct CounterRate {
    pub rate: f64,
    pub layer: String,
    pub before: u64,
    pub after: u64,
    pub start_ms: u64,
}

pub enum Reading {
    Missing,
    Warming(&'static str),
    Rate(CounterRate),
}

impl Reader {
    pub fn with_max_window(max_window_ms: u64) -> Self {
        Self {
            baseline: None,
            previous: None,
            max_window_ms,
        }
    }

    #[cfg(test)]
    fn update(&mut self, dump: &str, package: &str, stamp: u64) -> Reading {
        self.update_target(&LayerCounters::parse(dump), package, "", stamp, None)
    }

    pub fn update_target(
        &mut self,
        snapshot: &LayerCounters<'_>,
        package: &str,
        activity: &str,
        stamp: u64,
        evidence: Option<&mut String>,
    ) -> Reading {
        let current = snapshot.for_package(package);
        if current.is_empty() {
            self.baseline = None;
            self.previous = None;
            return Reading::Missing;
        }
        let epoch = snapshot.epoch;
        if let Some(previous) = &self.baseline
            && let (Some(current), Some(old)) = (epoch, previous.epoch)
            && current != old
        {
            self.baseline = None;
            self.previous = None;
        }
        let latest = self.baseline.as_ref();
        let older = latest.and_then(|latest| {
            // A half-second update can still use a roughly one-second measurement.
            self.previous.as_ref().filter(|older| {
                stamp.saturating_sub(latest.stamp) < 750
                    && (750..=1_250).contains(&stamp.saturating_sub(older.stamp))
            })
        });
        let previous_count = |layer: &str, current: u64| {
            let latest = latest?;
            let &last = latest.counters.get(layer)?;
            if current < last {
                return None;
            }
            if let Some(older) = older
                && let Some(&count) = older.counters.get(layer)
                && count <= last
            {
                return Some((older.stamp, count));
            }
            Some((latest.stamp, last))
        };
        let matches_activity = activity_matcher(activity);
        // Prefer the current activity before comparing deltas. If its layer has only
        // just appeared, the previous activity's idle layer cannot supply this rate.
        let activity_known = current.keys().any(|layer| matches_activity(layer));
        if let Some(evidence) = evidence {
            let mut matching: Vec<_> = current.iter().collect();
            matching.sort_unstable_by_key(|(layer, _)| (!matches_activity(layer), layer.as_str()));
            for (layer, after) in matching.into_iter().take(4) {
                let before = previous_count(layer, *after);
                let name = &layer[..layer.floor_char_boundary(layer.len().min(240))];
                let activity_match = matches_activity(layer);
                let _ = write!(
                    evidence,
                    "layer={name} activity_match={activity_match} before="
                );
                if let Some((start, before)) = before {
                    let _ = writeln!(evidence, "{before} after={after} start_ms={start}");
                } else {
                    let _ = writeln!(evidence, "none after={after}");
                }
            }
        }
        let reading = if let Some(latest) = latest {
            let elapsed = stamp.saturating_sub(latest.stamp);
            if !(250..=self.max_window_ms).contains(&elapsed) {
                Reading::Warming(
                    "SurfaceFlinger counter samples were too far apart or too close together",
                )
            } else {
                // Concurrent layers can present during the same screen frame. Use one layer.
                current
                    .iter()
                    .filter(|(layer, _)| !activity_known || matches_activity(layer))
                    .filter_map(|(layer, &after)| {
                        let (start, before) = previous_count(layer, after)?;
                        let rate = (after - before) as f64 * 1000.0 / (stamp - start) as f64;
                        (rate <= 1000.0).then_some((layer, start, before, after, rate))
                    })
                    .max_by(|(layer_a, _, _, _, a), (layer_b, _, _, _, b)| {
                        (*a > 0.0 && is_surface(layer_a))
                            .cmp(&(*b > 0.0 && is_surface(layer_b)))
                            .then_with(|| a.total_cmp(b))
                            .then_with(|| layer_a.cmp(layer_b))
                    })
                    .map_or(
                        Reading::Warming("Foreground layer changed or its frame counter reset"),
                        |(layer, start_ms, before, after, rate)| {
                            Reading::Rate(CounterRate {
                                rate,
                                layer: layer[..layer.floor_char_boundary(layer.len().min(512))]
                                    .to_owned(),
                                before,
                                after,
                                start_ms,
                            })
                        },
                    )
            }
        } else {
            Reading::Warming("Waiting for a second set of foreground layer counters")
        };
        self.previous = self.baseline.replace(Baseline {
            stamp,
            epoch,
            counters: current,
        });
        reading
    }
}

const LAYER_ARGS: &[&str] = &["-dump", "-maxlayers", "128"];
const KEEP_ENABLED_ARGS: &[&str] = &["-dump", "-maxlayers", "128", "-enable"];

pub struct LayerDump {
    pub text: String,
    pub restarted: bool,
}

pub fn read_layers(
    enable: bool,
    costs: &mut Vec<crate::timing::Cost>,
) -> std::io::Result<LayerDump> {
    read_with(enable, |args| {
        measured_dump(
            if args == ["-enable"] {
                "enable"
            } else {
                "timestats"
            },
            costs,
            || dump(args),
        )
    })
}

fn read_with(
    enable: bool,
    mut run: impl FnMut(&[&str]) -> std::io::Result<String>,
) -> std::io::Result<LayerDump> {
    if !enable {
        // AOSP dumps before enabling. Including -enable also recovers when
        // the service returns a retained snapshot after statistics were disabled.
        let text = run(KEEP_ENABLED_ARGS)?;
        if !text.trim().is_empty() {
            return Ok(LayerDump {
                text,
                restarted: false,
            });
        }
    }
    run(&["-enable"])?;
    let text = run(LAYER_ARGS)?;
    if text.trim().is_empty() {
        return Err(std::io::Error::other(
            "SurfaceFlinger TimeStats returned no data after enabling statistics",
        ));
    }
    Ok(LayerDump {
        text,
        restarted: true,
    })
}

#[derive(Default)]
pub struct ActiveLayer {
    layer: Option<String>,
    listed: Option<std::time::Instant>,
    misses: u8,
    retry_at: Option<std::time::Instant>,
    window_only: bool,
    window: WindowTimeline,
}

pub struct PresentRate {
    pub layer: String,
    pub start_ms: u64,
    pub end_ms: u64,
    pub frames: u64,
    pub rate: f64,
}

impl ActiveLayer {
    pub fn measure(
        &mut self,
        package: &str,
        activity: &str,
        costs: &mut Vec<crate::timing::Cost>,
        evidence: Option<&mut String>,
    ) -> Option<PresentRate> {
        let now = std::time::Instant::now();
        if self.retry_at.is_some_and(|at| now < at) {
            if let Some(raw) = evidence {
                let _ = writeln!(raw, "latency: retry pending");
            }
            return None;
        }
        let rate = self.probe(package, activity, costs, evidence);
        if rate.is_some() {
            self.misses = 0;
            self.retry_at = None;
        } else {
            self.misses = self.misses.saturating_add(1);
            if self.misses >= 2 {
                self.retry_at = Some(
                    now + std::time::Duration::from_secs(if self.misses >= 4 { 12 } else { 4 }),
                );
                self.listed = None;
            }
        }
        rate
    }

    fn probe(
        &mut self,
        package: &str,
        activity: &str,
        costs: &mut Vec<crate::timing::Cost>,
        mut evidence: Option<&mut String>,
    ) -> Option<PresentRate> {
        let now = std::time::Instant::now();
        let cached = self.layer.as_deref();
        let refresh_seconds = if cached.is_some_and(is_surface) {
            12
        } else {
            4
        };
        if self
            .listed
            .is_some_and(|last| now.duration_since(last).as_secs() < refresh_seconds)
        {
            let Some(cached) = cached else {
                if let Some(raw) = evidence {
                    let _ = writeln!(raw, "latency: cached lookup has no eligible layer");
                }
                return None;
            };
            if let Some(raw) = evidence.as_deref_mut() {
                let _ = writeln!(raw, "latency: cached layer");
            }
            let result = measure_layer(
                cached,
                self.window_only.then_some(&mut self.window),
                costs,
                evidence,
            );
            if result.is_none() {
                self.listed = None;
            }
            return result;
        }
        self.listed = Some(now);
        let list = match measured_dump("list", costs, || {
            dump_surfaceflinger(&["--list"], 256 * 1024)
        }) {
            Ok(list) => list,
            Err(error) => {
                self.layer = None;
                self.window = WindowTimeline::default();
                if let Some(raw) = evidence {
                    let _ = writeln!(raw, "latency: layer listing failed: {error}");
                }
                return None;
            }
        };
        let candidates = active_layers(&list, package, activity);
        if let Some(raw) = evidence.as_deref_mut() {
            let _ = writeln!(raw, "latency: {} matching layers", candidates.len());
        }
        let mut surfaces = candidates.iter().copied().filter(|layer| is_surface(layer));
        let window = if candidates.len() == 1 && !activity.is_empty() {
            candidates.iter().copied().find(|layer| !is_surface(layer))
        } else {
            None
        };
        let first_surface = surfaces.next();
        self.window_only = first_surface.is_none()
            && candidates.len() == 1
            && !activity.is_empty()
            && window
                .and_then(|name| name.rsplit_once('#'))
                .is_some_and(|(_, id)| id.parse::<u64>().is_ok());
        if !self.window_only {
            self.window = WindowTimeline::default();
        }
        self.layer = first_surface.or(window).map(str::to_owned);
        for layer in first_surface
            .into_iter()
            .chain(surfaces.take(1))
            .chain(window)
        {
            if let Some(rate) = measure_layer(
                layer,
                self.window_only.then_some(&mut self.window),
                costs,
                evidence.as_deref_mut(),
            ) {
                self.layer = Some(layer.to_owned());
                return Some(rate);
            }
        }
        None
    }
}

#[derive(Default)]
struct WindowTimeline {
    previous: Option<WindowObservation>,
}

struct WindowObservation {
    layer: String,
    present_ns: u64,
    checked_ms: u64,
    unchanged_since_ms: u64,
}

impl WindowTimeline {
    fn observe(
        &mut self,
        layer: &str,
        latest: Option<u64>,
        now_mono: u64,
        now_boot: u64,
    ) -> Option<u64> {
        let previous = self.previous.take();
        let latest = latest?;
        let previous = previous.filter(|old| {
            old.layer == layer
                && latest >= old.present_ns
                && now_boot.saturating_sub(old.checked_ms) <= 5_000
        });
        let unchanged_since_ms = previous
            .as_ref()
            .filter(|old| old.present_ns == latest)
            .map_or(now_boot, |old| old.unchanged_since_ms);
        // An old buffer is evidence only after observing this window present a recent frame.
        if previous.is_some() || now_mono.saturating_sub(latest) <= 750_000_000 {
            self.previous = Some(WindowObservation {
                layer: previous.map_or_else(|| layer.to_owned(), |old| old.layer),
                present_ns: latest,
                checked_ms: now_boot,
                unchanged_since_ms,
            });
        }
        (now_boot.saturating_sub(unchanged_since_ms) >= 750).then_some(unchanged_since_ms)
    }
}

fn measure_layer(
    layer: &str,
    window: Option<&mut WindowTimeline>,
    costs: &mut Vec<crate::timing::Cost>,
    evidence: Option<&mut String>,
) -> Option<PresentRate> {
    let output = measured_dump("latency", costs, || {
        dump_surfaceflinger(&["--latency", layer], 16 * 1024)
    });
    let now_mono = monotonic_ns()?;
    let now_boot = crate::platform::boottime_ms();
    let presents = presentation_times(output.as_deref().unwrap_or_default(), now_mono);
    let idle_since = window
        .and_then(|history| history.observe(layer, presents.last().copied(), now_mono, now_boot));
    let rate = present_rate(&presents, now_mono);
    if let Some(raw) = evidence {
        let name = &layer[..layer.floor_char_boundary(layer.len().min(160))];
        let newest_ms = presents.last().map(|last| (now_mono - last) / 1_000_000);
        let _ = write!(raw, "latency: layer={name} ");
        match output {
            Err(error) => {
                let _ = writeln!(raw, "read_failed={error}");
            }
            Ok(_) => {
                let outcome = if rate.is_some() {
                    "rate"
                } else if idle_since.is_some() {
                    "idle"
                } else if presents.is_empty() {
                    "no_presentations"
                } else {
                    "insufficient_recent_presentations"
                };
                let _ = writeln!(
                    raw,
                    "result={outcome} timestamps={} newest_age_ms={}",
                    presents.len(),
                    newest_ms.map_or_else(|| "-".into(), |age| age.to_string())
                );
            }
        }
    }
    if let Some((rate, frames, first, last)) = rate {
        return Some(PresentRate {
            layer: layer.to_owned(),
            start_ms: now_boot.saturating_sub((now_mono - first) / 1_000_000),
            end_ms: now_boot.saturating_sub((now_mono - last) / 1_000_000),
            frames,
            rate,
        });
    }
    Some(PresentRate {
        layer: layer.to_owned(),
        start_ms: idle_since?,
        end_ms: now_boot,
        frames: 0,
        rate: 0.0,
    })
}

pub fn is_surface(layer: &str) -> bool {
    layer.contains("SurfaceView[")
}

fn active_layers<'a>(list: &'a str, package: &str, activity: &str) -> Vec<&'a str> {
    let matches_activity = activity_matcher(activity);
    let mut candidates: Vec<_> = list
        .lines()
        .map(str::trim)
        .map(|line| {
            line.strip_prefix("RequestedLayerState{")
                .map_or(line, |body| {
                    body.split_once(" parentId=")
                        .map_or(body.trim_end_matches('}'), |(name, _)| name)
                })
        })
        .filter(|layer| {
            layer.len() <= 512
                && !layer.starts_with("Background for ")
                && package_in_layer(layer, package)
                && (activity.is_empty() || matches_activity(layer))
                && (is_surface(layer) || layer.starts_with(package) || layer.starts_with("VRI-"))
        })
        .collect();
    candidates.sort_unstable_by_key(|layer| {
        std::cmp::Reverse((
            is_surface(layer),
            layer.contains("(BLAST)"),
            layer
                .rsplit_once('#')
                .and_then(|(_, id)| id.parse::<u64>().ok())
                .unwrap_or(0),
        ))
    });
    candidates
}

fn presentation_times(output: &str, now: u64) -> Vec<u64> {
    let mut presents: Vec<u64> = output
        .lines()
        .skip(1)
        .filter_map(|row| row.split_ascii_whitespace().nth(1)?.parse::<u64>().ok())
        .filter(|stamp| *stamp > 0 && *stamp <= now)
        .collect();
    presents.sort_unstable();
    presents.dedup();
    presents
}

fn present_rate(presents: &[u64], now: u64) -> Option<(f64, u64, u64, u64)> {
    let oldest = now.saturating_sub(1_000_000_000);
    let presents = &presents[presents.partition_point(|stamp| *stamp <= oldest)..];
    let first = *presents.first()?;
    let last = *presents.last()?;
    let span = last - first;
    if span < 100_000_000 {
        return None;
    }
    let frames = (presents.len() - 1) as u64;
    let freshness = (span / frames * 3 / 2).clamp(300_000_000, 750_000_000);
    if now - last > freshness {
        return None;
    }
    let rate = frames as f64 * 1_000_000_000.0 / span as f64;
    (rate <= 1000.0).then_some((rate, frames, first, last))
}

fn monotonic_ns() -> Option<u64> {
    #[cfg(any(target_os = "android", target_os = "linux"))]
    {
        let mut time = libc::timespec {
            tv_sec: 0,
            tv_nsec: 0,
        };
        // SAFETY: clock_gettime writes to the provided timespec.
        if unsafe { libc::clock_gettime(libc::CLOCK_MONOTONIC, &mut time) } == 0 {
            return Some(time.tv_sec as u64 * 1_000_000_000 + time.tv_nsec as u64);
        }
    }
    None
}

fn measured_dump(
    name: &'static str,
    costs: &mut Vec<crate::timing::Cost>,
    run: impl FnOnce() -> std::io::Result<String>,
) -> std::io::Result<String> {
    let (result, mut cost) = crate::timing::timed(name, run);
    cost.failed = result.is_err();
    costs.push(cost);
    result
}

fn dump(args: &[&str]) -> std::io::Result<String> {
    let args: Vec<_> = std::iter::once("--timestats")
        .chain(args.iter().copied())
        .collect();
    dump_surfaceflinger(&args, 768 * 1024)
}

fn dump_surfaceflinger(args: &[&str], limit: usize) -> std::io::Result<String> {
    use std::{
        io,
        process::{Command, Stdio},
    };
    if !cfg!(target_os = "android") {
        return Err(io::Error::other(
            "SurfaceFlinger is only available on Android",
        ));
    }
    let mut child = Command::new("/system/bin/timeout")
        .args([
            "-k",
            "1",
            "2",
            "/system/bin/dumpsys",
            "-t",
            "1",
            "SurfaceFlinger",
        ])
        .args(args)
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()?;
    let stdout = child.stdout.take().expect("piped stdout");
    let stderr = child.stderr.take().expect("piped stderr");
    let (status, (stdout, cut), (stderr, _)) = std::thread::scope(|scope| {
        let out = scope.spawn(|| read_bounded(stdout, limit));
        let err = scope.spawn(|| read_bounded(stderr, 1024));
        let status = child.wait();
        Ok::<_, io::Error>((
            status?,
            out.join()
                .map_err(|_| io::Error::other("stdout reader stopped"))??,
            err.join()
                .map_err(|_| io::Error::other("stderr reader stopped"))??,
        ))
    })?;
    if !status.success() {
        return Err(io::Error::other(format!(
            "SurfaceFlinger {}: {status} {}",
            args[0],
            String::from_utf8_lossy(&stderr).trim(),
        )));
    }
    if cut {
        return Err(io::Error::other(
            "SurfaceFlinger output exceeded the diagnostic limit",
        ));
    }
    Ok(String::from_utf8_lossy(&stdout).into_owned())
}

fn read_bounded(mut pipe: impl std::io::Read, limit: usize) -> std::io::Result<(Vec<u8>, bool)> {
    let mut output = Vec::new();
    let mut buffer = [0u8; 8192];
    let mut truncated = false;
    loop {
        let size = pipe.read(&mut buffer)?;
        if size == 0 {
            return Ok((output, truncated));
        }
        let retained = size.min(limit - output.len());
        output.extend_from_slice(&buffer[..retained]);
        truncated |= retained < size;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn latency_fallback_uses_current_game_surfaces_and_fresh_presents() {
        let list = concat!(
            "RequestedLayerState{SurfaceView[app.game/app.game.Play](BLAST)#90 parentId=1}\n",
            "SurfaceView[app.game/.Play]#89\n",
            "RequestedLayerState{Background for SurfaceView[app.game/.Play](BLAST)#92 parentId=1}\n",
            "SurfaceView[app.game/.Menu](BLAST)#91\n",
            "SurfaceView[app.game.extra/.Play](BLAST)#93\n",
            "app.game/.Play#94\n",
        );
        assert_eq!(
            active_layers(list, "app.game", "app.game/.Play"),
            [
                "SurfaceView[app.game/app.game.Play](BLAST)#90",
                "SurfaceView[app.game/.Play]#89",
                "app.game/.Play#94",
            ]
        );
        let list = concat!(
            "RequestedLayerState{Window:12 type=1 app.game/app.game.Play#95 parentId=1}\n",
            "RequestedLayerState{app.game/app.game.Play 11-24 23:20:00.563#97 parentId=95}\n",
            "VRI-app.game/.Play#96\n",
            "ActivityRecord{app.game/.Play#98}\n",
            "app.game/.Menu#99\n",
        );
        assert_eq!(
            active_layers(list, "app.game", "app.game/.Play"),
            [
                "app.game/app.game.Play 11-24 23:20:00.563#97",
                "VRI-app.game/.Play#96",
            ]
        );
        let output = concat!(
            "8333333\n0 1000000000 0\n0 2010000000 0\n0 2010000000 0\n",
            "0 2060000000 0\n0 2110000000 0\n0 9223372036854775807 0\n",
        );
        let read_rate = |output, now| present_rate(&presentation_times(output, now), now);
        assert_eq!(
            read_rate(output, 2_120_000_000),
            Some((20.0, 2, 2_010_000_000, 2_110_000_000))
        );
        assert_eq!(read_rate(output, 2_450_000_000), None);
        let low = "8333333\n0 2000000000 0\n0 2500000000 0\n";
        assert_eq!(
            read_rate(low, 2_890_000_000),
            Some((2.0, 1, 2_000_000_000, 2_500_000_000))
        );
        assert_eq!(read_rate(low, 3_250_000_000), None);
    }

    #[test]
    fn idle_window_requires_two_observations_and_a_recent_frame() {
        let mut window = WindowTimeline::default();
        let layer = "app.feed/.Main#10";
        let observe = |window: &mut WindowTimeline, name, latest, now_ms| {
            window.observe(name, latest, now_ms * 1_000_000, now_ms)
        };
        let recent = Some(2_900_000_000);
        let old = Some(500_000_000);
        assert_eq!(observe(&mut window, layer, old, 2_000), None);
        assert_eq!(observe(&mut window, layer, old, 3_000), None);
        assert_eq!(observe(&mut window, layer, recent, 3_100), None);
        assert_eq!(observe(&mut window, layer, recent, 3_600), None);
        assert_eq!(observe(&mut window, layer, recent, 4_100), Some(3_100));
        assert_eq!(observe(&mut window, layer, recent, 5_100), Some(3_100));
        assert_eq!(observe(&mut window, layer, None, 6_100), None);
        assert_eq!(observe(&mut window, layer, recent, 7_100), None);

        let resumed = Some(7_900_000_000);
        assert_eq!(observe(&mut window, layer, resumed, 8_000), None);
        assert_eq!(
            observe(&mut window, "app.feed/.Main#11", resumed, 9_000),
            None
        );
        assert_eq!(observe(&mut window, layer, resumed, 10_000), None);
        assert_eq!(
            observe(&mut window, layer, Some(10_900_000_000), 11_000),
            None
        );
        assert_eq!(
            observe(&mut window, layer, Some(10_900_000_000), 17_000),
            None
        );
    }

    #[test]
    fn empty_dump_reenables_statistics_and_retries_once() {
        let mut expected = [
            (KEEP_ENABLED_ARGS, "\n  "),
            (&["-enable"][..], ""),
            (LAYER_ARGS, "SurfaceFlinger TimeStats:"),
        ]
        .into_iter();
        let result = read_with(false, |args| {
            let (command, output) = expected.next().expect("unexpected TimeStats command");
            assert_eq!(args, command);
            Ok(output.into())
        })
        .unwrap();
        assert!(result.restarted);
        assert!(expected.next().is_none());
        assert!(read_with(true, |_| Ok(String::new())).is_err());
    }

    #[test]
    fn steady_state_keeps_statistics_enabled_with_one_call() {
        let mut calls = 0;
        let result = read_with(false, |args| {
            calls += 1;
            assert_eq!(args, KEEP_ENABLED_ARGS);
            Ok("SurfaceFlinger TimeStats:".into())
        })
        .unwrap();
        assert_eq!(calls, 1);
        assert!(!result.restarted);
    }

    #[test]
    fn a_new_epoch_resets_even_if_the_new_counter_passes_the_old_one() {
        let mut reader = Reader::default();
        let read = |reader: &mut Reader, stats_start, frames, now| {
            reader.update(
                &format!("statsStart = {stats_start}\nlayerName = VRI-app.game/.Main#2\ntotalFrames = {frames}"),
                "app.game",
                now,
            )
        };
        assert!(matches!(read(&mut reader, 1, 3, 1000), Reading::Warming(_)));
        assert!(matches!(
            read(&mut reader, 2, 70, 2000),
            Reading::Warming(_)
        ));
        assert!(matches!(
            read(&mut reader, 2, 100, 3000),
            Reading::Rate(CounterRate { rate: 30.0, .. })
        ));
    }

    #[test]
    fn half_second_updates_use_the_last_second_and_reject_resets() {
        let mut reader = Reader::default();
        let read = |reader: &mut Reader, frames, now| {
            reader.update(
                &format!("layerName = SurfaceView[com.game/.Main]#2\ntotalFrames = {frames}"),
                "com.game",
                now,
            )
        };
        read(&mut reader, 100, 1_000);
        read(&mut reader, 112, 1_500);
        assert!(matches!(
            read(&mut reader, 125, 2_000),
            Reading::Rate(CounterRate {
                rate: 25.0,
                start_ms: 1_000,
                ..
            })
        ));
        assert!(matches!(read(&mut reader, 120, 2_500), Reading::Warming(_)));
        let changed = "layerName = SurfaceView[com.game/.Main]#3\ntotalFrames =";
        reader.update(&format!("{changed} 4"), "com.game", 3_000);
        assert!(matches!(
            reader.update(&format!("{changed} 16"), "com.game", 3_500),
            Reading::Rate(CounterRate {
                rate: 24.0,
                start_ms: 3_000,
                ..
            })
        ));
    }

    #[test]
    fn counts_only_matching_layers_and_preserves_zero() {
        let mut reader = Reader::default();
        let dump = |current| {
            format!(
                "totalFrames = 50000\nlayerName = SurfaceView[com.game/.Main](BLAST)#2\n\
                 totalFrames = {current}\nlayerName = com.game.other/.Main#1\ntotalFrames = 9000"
            )
        };
        assert!(matches!(
            reader.update(&dump(800), "com.game", 1_000),
            Reading::Warming(_)
        ));
        assert!(matches!(
            reader.update(&dump(843), "com.game", 2_000),
            Reading::Rate(CounterRate {
                rate: 43.0,
                start_ms: 1_000,
                before: 800,
                after: 843,
                ..
            })
        ));
        assert!(matches!(
            reader.update(&dump(843), "com.game", 3_000),
            Reading::Rate(CounterRate { rate: 0.0, .. })
        ));
        assert!(matches!(
            reader.update(&dump(3), "com.game", 4_000),
            Reading::Warming(_)
        ));
        assert!(matches!(
            reader.update(&dump(9000), "com.games", 4_000),
            Reading::Missing
        ));
    }

    #[test]
    fn reads_package_field_after_the_counter() {
        let dump = "layerName = Game#1\ntotalFrames = 42\npackageName = com.game\n\
                    layerName = VRI-com.game/.Main#3\npackageName = \ntotalFrames = 3";
        let snapshot = LayerCounters::parse(dump);
        let game = snapshot.for_package("com.game");
        assert_eq!(game.get("Game#1"), Some(&42));
        assert_eq!(game.get("VRI-com.game/.Main#3"), Some(&3));
        assert!(snapshot.for_package("com.other").is_empty());
    }

    #[test]
    fn an_active_game_surface_has_priority_over_its_ui_layer() {
        let mut reader = Reader::default();
        let before = "layerName = SurfaceView[app.game/.Main]#1\ntotalFrames = 100\n\
                      layerName = SurfaceView[app.game/.Main]#3\ntotalFrames = 200\n\
                      layerName = VRI-app.game/.Main#2\ntotalFrames = 100";
        let after = "layerName = SurfaceView[app.game/.Main]#1\ntotalFrames = 130\n\
                     layerName = SurfaceView[app.game/.Main]#3\ntotalFrames = 224\n\
                     layerName = VRI-app.game/.Main#2\ntotalFrames = 220";
        assert!(matches!(
            reader.update(before, "app.game", 1_000),
            Reading::Warming(_)
        ));
        assert!(matches!(
            reader.update(after, "app.game", 2_000),
            Reading::Rate(CounterRate {rate: 30.0, layer, ..}) if layer.ends_with("#1")
        ));
    }

    #[test]
    fn a_new_activity_layer_warms_up_without_using_the_previous_window() {
        let mut reader = Reader::default();
        let before = "layerName = VRI-app.game/.Other#1\ntotalFrames = 100";
        let next = |frames| {
            format!(
                "layerName = VRI-app.game/.Other#1\ntotalFrames = 220\n\
            layerName = VRI-app.game/app.game.Main#2\ntotalFrames = {frames}"
            )
        };
        let mut read = |dump: &str, seconds: u64| {
            reader.update_target(
                &LayerCounters::parse(dump),
                "app.game",
                "app.game/.Main",
                1000 * (seconds + 1),
                None,
            )
        };
        assert!(matches!(read(before, 0), Reading::Warming(_)));
        assert!(matches!(read(&next(10), 1), Reading::Warming(_)));
        assert!(matches!(
            read(&next(48), 2),
            Reading::Rate(CounterRate { rate: 38.0, .. })
        ));
    }

    #[test]
    fn capture_lists_activity_candidates_and_resets_after_a_suspend_gap() {
        let mut reader = Reader::default();
        let dump = "layerName = VRI-app.game/.Other#1\ntotalFrames = 9\n\
                    layerName = VRI-app.game/.Main#2\ntotalFrames = 20";
        let snapshot = LayerCounters::parse(dump);
        assert!(matches!(
            reader.update_target(&snapshot, "app.game", "app.game/.Main", 1_000, None),
            Reading::Warming(_)
        ));
        let mut evidence = String::new();
        let reading = reader.update_target(
            &snapshot,
            "app.game",
            "app.game/.Main",
            6_000,
            Some(&mut evidence),
        );
        assert!(matches!(reading, Reading::Warming(detail) if detail.contains("too far apart")));
        assert!(
            evidence
                .starts_with("layer=VRI-app.game/.Main#2 activity_match=true before=20 after=20")
        );
        assert!(
            evidence.contains("layer=VRI-app.game/.Other#1 activity_match=false before=9 after=9")
        );
    }
}
