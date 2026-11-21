use stari_protocol::wire::{Capability, Quality, Sample};
use std::{
    collections::BTreeMap,
    fs,
    io::{self, Read},
    path::PathBuf,
    time::{Duration, Instant},
};

// All paths are fixed or discovered beneath known kernel class directories. No
// caller-supplied path, subprocess, recursive scan or settings write is permitted.
type CounterSnapshot = Option<(Instant, BTreeMap<String, (u64, u64)>)>;

pub struct Collector {
    root: PathBuf,
    cpu: CounterSnapshot,
    network: CounterSnapshot,
    gpu_freq: Vec<(String, f64, bool)>,
    gpu_usage: Vec<(String, bool)>,
    gpu_profile: String,
    gpu_selected_freq: Option<usize>,
    gpu_selected_usage: Option<usize>,
    gpu_probe_freq: Instant,
    gpu_probe_usage: Instant,
    fpsgo_paths: Vec<String>,
    panel_fps_paths: Vec<String>,
    fpsgo_selected: Option<usize>,
    panel_fps_selected: Option<usize>,
    fps_probe: Instant,
    thermal: Vec<String>,
    cpu_freq: Vec<String>,
}
impl Default for Collector {
    fn default() -> Self {
        Self::new()
    }
}
impl Collector {
    pub fn new() -> Self {
        Self::at(PathBuf::from("/"))
    }
    fn at(root: PathBuf) -> Self {
        let mut c = Self {
            root,
            cpu: None,
            network: None,
            gpu_freq: vec![
                ("/sys/kernel/ged/hal/current_freqency".into(), 1000.0, true),
                ("/sys/class/kgsl/kgsl-3d0/clock_mhz".into(), 1.0, false),
                (
                    "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq".into(),
                    1_000_000.0,
                    false,
                ),
                (
                    "/sys/class/kgsl/kgsl-3d0/cur_gpu_clock_freq".into(),
                    1_000_000.0,
                    false,
                ),
            ],
            gpu_usage: vec![
                ("/sys/kernel/ged/hal/gpu_utilization".into(), true),
                ("/sys/module/ged/parameters/gpu_loading".into(), true),
                ("/proc/mali/utilization".into(), true),
                ("/proc/mtk_mali/utilization".into(), true),
                ("/sys/kernel/debug/ged/hal/gpu_utilization".into(), true),
                ("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage".into(), false),
                ("/sys/class/kgsl/kgsl-3d0/gpu_load".into(), false),
            ],
            gpu_profile: String::new(),
            gpu_selected_freq: None,
            gpu_selected_usage: None,
            gpu_probe_freq: Instant::now(),
            gpu_probe_usage: Instant::now(),
            fpsgo_paths: vec![
                "/sys/kernel/fpsgo/fstb/fpsgo_status".into(),
                "/sys/kernel/debug/fpsgo/fstb/fpsgo_status".into(),
                "/proc/perfmgr/fstb/fpsgo_status".into(),
                "/proc/fpsgo/fstb/fpsgo_status".into(),
                "/sys/kernel/fpsgo_v3/fstb/fpsgo_status".into(),
                "/sys/kernel/fpsgo_v8/fstb/fpsgo_status".into(),
                "/sys/kernel/debug/fpsgo_v3/fstb/fpsgo_status".into(),
                "/proc/fpsgo_v3/fstb/fpsgo_status".into(),
                "/sys/kernel/fpsgo/fstb/fstb_info".into(),
                "/proc/perfmgr/fstb/fstb_info".into(),
            ],
            panel_fps_paths: vec![
                "/sys/class/drm/sde-crtc-0/measured_fps".into(),
                "/sys/class/graphics/fb0/measured_fps".into(),
                "/sys/class/drm/res_info_fps".into(),
                "/sys/devices/platform/soc/ae00000.qcom,mdss_mdp/drm/card0/card0-DSI-1/measured_fps".into(),
                "/sys/kernel/debug/dri/0/measured_fps".into(),
                "/sys/kernel/ged/hal/fps".into(),
                "/sys/kernel/debug/ged/hal/fps".into(),
            ],
            fpsgo_selected: None,
            panel_fps_selected: None,
            fps_probe: Instant::now(),
            thermal: vec![],
            cpu_freq: vec![],
        };
        for entry in c.entries("/sys/class/devfreq") {
            let name = entry.file_name().to_string_lossy().to_string();
            let kind = name.to_lowercase();
            if kind.contains("gpu") || kind.contains("mali") || kind.contains("kgsl") {
                let base = format!("/sys/class/devfreq/{name}");
                let mtk = !kind.contains("kgsl");
                c.gpu_freq
                    .push((format!("{base}/cur_freq"), 1_000_000.0, mtk));
                c.gpu_usage.push((format!("{base}/load"), mtk));
                c.gpu_usage.push((format!("{base}/utilization"), mtk));
                c.gpu_usage.push((format!("{base}/gpu_loading"), mtk));
            }
        }
        // DRM connector/CRTC names differ between vendors; discover only direct
        // measured_fps nodes under the bounded DRM class directory.
        for entry in c.entries("/sys/class/drm") {
            let name = entry.file_name().to_string_lossy().to_string();
            if name.starts_with("card") {
                let base = format!("/sys/class/drm/{name}");
                for path in [
                    format!("{base}/measured_fps"),
                    format!("{base}/panel/measured_fps"),
                ] {
                    if c.read(&path).is_ok() && !c.panel_fps_paths.contains(&path) {
                        c.panel_fps_paths.push(path);
                    }
                }
                let device = format!("{base}/device");
                for child in c.entries(&device) {
                    let child = child.file_name().to_string_lossy().to_string();
                    for path in [
                        format!("{device}/{child}/measured_fps"),
                        format!("{device}/{child}/panel/measured_fps"),
                    ] {
                        if c.read(&path).is_ok() && !c.panel_fps_paths.contains(&path) {
                            c.panel_fps_paths.push(path);
                        }
                    }
                }
            }
        }
        for entry in c.entries("/sys/devices/system/cpu") {
            let name = entry.file_name().to_string_lossy().to_string();
            if name
                .strip_prefix("cpu")
                .is_some_and(|s| !s.is_empty() && s.chars().all(|ch| ch.is_ascii_digit()))
            {
                c.cpu_freq.push(format!(
                    "/sys/devices/system/cpu/{name}/cpufreq/scaling_cur_freq"
                ));
            }
        }
        for entry in c.entries("/sys/class/thermal") {
            let name = entry.file_name().to_string_lossy().to_string();
            if !name.starts_with("thermal_zone") {
                continue;
            }
            let base = format!("/sys/class/thermal/{name}");
            let kind = c
                .read(&format!("{base}/type"))
                .unwrap_or_default()
                .to_lowercase();
            // Do not relabel battery, skin, charger, GPU or modem temperatures as CPU.
            if kind.contains("cpu") || kind.contains("soc") || kind.starts_with("tsens_tz_sensor") {
                c.thermal.push(format!("{base}/temp"));
            }
        }
        c
    }
    fn path(&self, path: &str) -> PathBuf {
        self.root.join(path.trim_start_matches('/'))
    }
    fn entries(&self, path: &str) -> Vec<fs::DirEntry> {
        fs::read_dir(self.path(path))
            .map(|v| v.filter_map(Result::ok).take(256).collect())
            .unwrap_or_default()
    }
    fn read(&self, path: &str) -> io::Result<String> {
        let mut value = String::new();
        fs::File::open(self.path(path))?
            .take(65_537)
            .read_to_string(&mut value)?;
        if value.len() > 65_536 {
            return Err(io::Error::other("kernel node exceeds limit"));
        }
        Ok(value)
    }
    fn number(&self, path: &str) -> Option<f64> {
        self.read(path)
            .ok()?
            .trim()
            .parse::<f64>()
            .ok()
            .filter(|n| n.is_finite())
    }

    pub fn capabilities(&self) -> Vec<Capability> {
        crate::metric_ids().iter().map(|id| {
            let (available, source, detail) = match *id {
                "cpu" => (self.read("/proc/stat").is_ok(), "/proc/stat", "CPU usage deltas; frequency from cpufreq kHz"),
                "gpu" => (self.gpu_freq.iter().any(|(p,_,_)| self.read(p).is_ok()) || self.gpu_usage.iter().any(|(p,_)| self.read(p).is_ok()), "GPU kernel nodes", "Selected readable adapter; usage and frequency have separate availability"),
                "ram" | "swap" => (self.read("/proc/meminfo").is_ok(), "/proc/meminfo", "MemAvailable / SwapFree"),
                "network" => (self.read("/proc/net/dev").is_ok(), "/proc/net/dev", "Physical Wi-Fi/mobile/ethernet interfaces; excludes loopback/VPN to avoid double counting"),
                "cpu_temperature" => (!self.thermal.is_empty(), "thermal_zone", "Maximum identified CPU/SoC thermal zone; not battery or skin"),
                "fps" => (
                    self.fpsgo_paths.iter().any(|p| self.read(p).is_ok())
                        || self.panel_fps_paths.iter().any(|p| self.read(p).is_ok()),
                    "MTK FPSGO / display measured_fps",
                    "Prefers MTK per-process FPSGO; legacy measured_fps is a panel rate, not an app-render rate",
                ),
                "time" | "date" => (true, "display local clock", "Rendered locally without hardware sampling"),
                _ => (self.entries("/sys/class/power_supply").iter().any(|e| e.file_name() == "battery" || e.file_name() == "bms"), "power_supply ABI", "Voltage/current micro-units; temperature tenths C; charging direction from status"),
            };
            Capability { metric_id: (*id).into(), available, source: source.into(), detail: detail.into() }
        }).collect()
    }

    pub fn sample(&mut self, ids: &[String], profile: &str, power_multiplier: f64) -> Vec<Sample> {
        ids.iter()
            .map(|id| {
                let mut sample = match id.as_str() {
                    "cpu" => self.cpu_sample(),
                    "gpu" => self.gpu_sample(profile),
                    "ram" | "swap" => self.memory_sample(id),
                    "network" => self.network_sample(),
                    "cpu_temperature" => self.temperature_sample(),
                    "battery_temperature"
                    | "battery_voltage"
                    | "battery_current"
                    | "battery_power" => self.battery_sample(id, power_multiplier),
                    "fps" => self.fps_sample(),
                    _ => missing(id, "Rendered locally or unsupported metric"),
                };
                sample.boottime_ms = boottime_ms();
                sample
            })
            .collect()
    }
    fn fps_sample(&mut self) -> Sample {
        let now = Instant::now();
        if let Some(index) = self.fpsgo_selected {
            if let Some(value) = self
                .read(&self.fpsgo_paths[index])
                .ok()
                .and_then(|v| parse_fpsgo(&v))
            {
                return fps_value(
                    value,
                    "mtk.fpsgo",
                    &self.fpsgo_paths[index],
                    "MTK FPSGO per-process queue-buffer rate",
                );
            }
            self.fpsgo_selected = None;
            self.fps_probe = now;
        }
        if let Some(index) = self.panel_fps_selected {
            if let Some(value) = self
                .read(&self.panel_fps_paths[index])
                .ok()
                .and_then(|v| parse_measured_fps(&v))
            {
                return fps_value(
                    value,
                    "panel",
                    &self.panel_fps_paths[index],
                    "Legacy panel measured_fps; this is panel activity, not foreground-app FPS",
                );
            }
            self.panel_fps_selected = None;
            self.fps_probe = now;
        }
        if now < self.fps_probe {
            return missing(
                "fps",
                "No readable FPSGO or measured_fps source; no synthetic Choreographer fallback",
            );
        }
        self.fps_probe = now + Duration::from_secs(30);
        for (index, path) in self.fpsgo_paths.iter().enumerate() {
            if let Some(value) = self.read(path).ok().and_then(|v| parse_fpsgo(&v)) {
                self.fpsgo_selected = Some(index);
                return fps_value(
                    value,
                    "mtk.fpsgo",
                    path,
                    "MTK FPSGO per-process queue-buffer rate; when no foreground package is available, highest active process rate is used",
                );
            }
        }
        for (index, path) in self.panel_fps_paths.iter().enumerate() {
            if let Some(value) = self.read(path).ok().and_then(|v| parse_measured_fps(&v)) {
                self.panel_fps_selected = Some(index);
                return fps_value(
                    value,
                    "panel",
                    path,
                    "Legacy panel measured_fps; this is panel activity, not foreground-app FPS",
                );
            }
        }
        missing(
            "fps",
            "No readable FPSGO or measured_fps source; no synthetic Choreographer fallback",
        )
    }
    fn cpu_sample(&mut self) -> Sample {
        let text = match self.read("/proc/stat") {
            Ok(v) => v,
            Err(e) => return missing("cpu", &e.to_string()),
        };
        let current = parse_cpu(&text);
        if current.is_empty() {
            return missing("cpu", "Malformed /proc/stat");
        }
        let now = Instant::now();
        let previous = self.cpu.replace((now, current.clone()));
        let mut s = base("cpu", "%", "/proc/stat");
        if let Some((_, old)) = previous.filter(|(t, _)| now.duration_since(*t).as_secs() < 120) {
            if let (Some(&a), Some(&b)) = (old.get("cpu"), current.get("cpu"))
                && let Some(v) = cpu_delta(a, b)
            {
                s.value = v;
                s.has_usage = true;
            }
            s.values = current
                .iter()
                .filter(|(name, _)| name.as_str() != "cpu")
                .map(|(name, &next)| {
                    old.get(name)
                        .and_then(|&prev| cpu_delta(prev, next))
                        .unwrap_or(f64::NAN)
                })
                .collect();
            // Preserve missing per-core slots without transporting NaN across clients.
            if s.values.iter().any(|v| !v.is_finite()) {
                s.values.clear();
            }
        }
        let frequencies: Vec<_> = self
            .cpu_freq
            .iter()
            .filter_map(|p| self.number(p))
            .filter(|v| *v > 0.0 && *v < 20_000_000.0)
            .map(|v| v / 1000.0)
            .collect();
        if !frequencies.is_empty() {
            s.minimum = frequencies.iter().copied().fold(f64::INFINITY, f64::min);
            s.maximum = frequencies.iter().copied().fold(0.0, f64::max);
            s.has_frequency = true;
        }
        s.text = format!("{} cores", current.len().saturating_sub(1));
        if !s.has_usage && !s.has_frequency {
            s.quality = Quality::WarmingUp as i32;
        }
        if !s.has_usage {
            s.detail =
                "CPU usage needs two progressing snapshots; stale baselines discarded".into();
        }
        s
    }
    fn gpu_usage_at(&self, index: usize) -> Option<f64> {
        self.read(&self.gpu_usage[index].0)
            .ok()
            .and_then(|v| parse_usage(&v))
    }
    fn gpu_freq_at(&self, index: usize) -> Option<f64> {
        let (path, divisor, _) = &self.gpu_freq[index];
        self.read(path)
            .ok()
            .and_then(|v| {
                if path.ends_with("current_freqency") {
                    // GED ABI: current OPP index followed by current frequency in kHz.
                    let fields: Vec<_> = v.split_whitespace().collect();
                    if fields.len() == 2 && fields[0].parse::<u32>().is_ok() {
                        fields[1].parse::<f64>().ok()
                    } else {
                        None
                    }
                } else {
                    v.trim().parse::<f64>().ok()
                }
            })
            .map(|v| v / divisor)
            .filter(|v| v.is_finite() && (0.0..=5000.0).contains(v))
    }
    fn gpu_sample(&mut self, profile: &str) -> Sample {
        let mut s = base("gpu", "%", "GPU adapter");
        let now = Instant::now();
        if self.gpu_profile != profile {
            self.gpu_profile = profile.into();
            self.gpu_selected_freq = None;
            self.gpu_selected_usage = None;
            self.gpu_probe_freq = now;
            self.gpu_probe_usage = now;
        }
        let allowed = |mtk: bool| {
            profile == "auto" || (profile == "mtk" && mtk) || (profile == "qualcomm" && !mtk)
        };
        let mut usage = self
            .gpu_selected_usage
            .and_then(|i| self.gpu_usage_at(i).map(|v| (i, v)));
        if usage.is_none() && (self.gpu_selected_usage.is_some() || now >= self.gpu_probe_usage) {
            usage = self
                .gpu_usage
                .iter()
                .enumerate()
                .filter(|(_, (_, mtk))| allowed(*mtk))
                .find_map(|(i, _)| self.gpu_usage_at(i).map(|v| (i, v)));
            self.gpu_selected_usage = usage.map(|(i, _)| i);
            self.gpu_probe_usage = now + Duration::from_secs(30);
        }
        if let Some((index, value)) = usage {
            s.value = value;
            s.has_usage = true;
            s.source = self.gpu_usage[index].0.clone();
        }
        let mut frequency = self
            .gpu_selected_freq
            .and_then(|i| self.gpu_freq_at(i).map(|v| (i, v)));
        if frequency.is_none() && (self.gpu_selected_freq.is_some() || now >= self.gpu_probe_freq) {
            frequency = self
                .gpu_freq
                .iter()
                .enumerate()
                .filter(|(_, (_, _, mtk))| allowed(*mtk))
                .find_map(|(i, _)| self.gpu_freq_at(i).map(|v| (i, v)));
            self.gpu_selected_freq = frequency.map(|(i, _)| i);
            self.gpu_probe_freq = now + Duration::from_secs(30);
        }
        if let Some((index, value)) = frequency {
            let path = &self.gpu_freq[index].0;
            s.minimum = value;
            s.maximum = value;
            s.has_frequency = true;
            s.source = if s.has_usage {
                format!("{}; {path}", s.source)
            } else {
                path.clone()
            };
        }
        if !s.has_usage && !s.has_frequency {
            return missing("gpu", "No readable GPU adapter for selected profile");
        }
        s.detail = "Adapter units are fixed by kernel ABI; zero is a valid idle reading".into();
        s
    }
    fn memory_sample(&self, id: &str) -> Sample {
        let Some(fields) = self.read("/proc/meminfo").ok().map(|v| parse_memory(&v)) else {
            return missing(id, "Cannot read /proc/meminfo");
        };
        let (total, free) = if id == "ram" {
            ("MemTotal", "MemAvailable")
        } else {
            ("SwapTotal", "SwapFree")
        };
        let (Some(&total), Some(&free)) = (fields.get(total), fields.get(free)) else {
            return missing(id, "Required memory counters missing");
        };
        let mut s = base(id, "%", "/proc/meminfo");
        if total == 0 && id == "swap" {
            s.value = 0.0;
            s.detail = "Swap is disabled".into();
            return s;
        }
        if total == 0 || free > total {
            return missing(id, "Invalid memory counters");
        }
        s.value = (total - free) as f64 / total as f64 * 100.0;
        s.minimum = (total - free) as f64 * 1024.0;
        s.maximum = total as f64 * 1024.0;
        s
    }
    fn battery_value(&self, field: &str) -> Option<(f64, String)> {
        for supply in ["battery", "bms"] {
            let path = format!("/sys/class/power_supply/{supply}/{field}");
            if let Some(v) = self.number(&path) {
                return Some((v, path));
            }
        }
        None
    }
    fn battery_sample(&self, id: &str, multiplier: f64) -> Sample {
        let (field, unit, scale) = match id {
            "battery_temperature" => ("temp", "°C", 10.0),
            "battery_voltage" => ("voltage_now", "V", 1_000_000.0),
            _ => ("current_now", "A", 1_000_000.0),
        };
        let Some((raw, path)) = self.battery_value(field) else {
            return missing(id, "Required power_supply node missing or unreadable");
        };
        let mut s = base(id, unit, &path);
        s.value = raw / scale;
        if id == "battery_temperature" {
            if !(-50.0..=150.0).contains(&s.value) {
                return missing(id, "Temperature outside ABI range");
            }
        } else if id == "battery_voltage" {
            if !(0.0..=20.0).contains(&s.value) {
                return missing(id, "Voltage outside ABI range; vendor units need adapter");
            }
        } else {
            let status = self
                .read("/sys/class/power_supply/battery/status")
                .unwrap_or_default();
            s.value = match status.trim() {
                "Charging" => s.value.abs(),
                "Discharging" => -s.value.abs(),
                // At full/idle preserve the signed kernel value: no inferred charging state.
                "Full" | "Not charging" => s.value,
                _ => {
                    return missing(
                        id,
                        "Battery direction is unknown; refusing to infer it from vendor current sign",
                    );
                }
            };
            if s.value.abs() > 100.0 {
                return missing(id, "Current outside ABI range; vendor units need adapter");
            }
            if id == "battery_power" {
                let Some((voltage, voltage_path)) = self.battery_value("voltage_now") else {
                    return missing(id, "Voltage missing for power calculation");
                };
                if !(0.0..=20_000_000.0).contains(&voltage) {
                    return missing(id, "Invalid voltage for power calculation");
                }
                s.value *= voltage / 1_000_000.0 * multiplier;
                s.unit = "W".into();
                s.source = format!("{path}; {voltage_path}");
            }
            s.detail = format!(
                "Positive charging, negative discharging; status={}; power calibration={multiplier}",
                status.trim()
            );
        }
        s
    }
    fn temperature_sample(&self) -> Sample {
        let mut values: Vec<_> = self
            .thermal
            .iter()
            .filter_map(|p| self.number(p).map(|v| (v / 1000.0, p)))
            .filter(|(v, _)| (-50.0..=200.0).contains(v))
            .collect();
        values.sort_by(|a, b| a.0.total_cmp(&b.0));
        let Some((v, p)) = values.last() else {
            return missing(
                "cpu_temperature",
                "No readable identified CPU/SoC thermal zone",
            );
        };
        let mut s = base("cpu_temperature", "°C", p);
        s.value = *v;
        s.detail = "Maximum identified CPU/SoC sensor (thermal ABI millidegrees)".into();
        s
    }
    fn network_sample(&mut self) -> Sample {
        let Some(current) = self.read("/proc/net/dev").ok().map(|v| parse_network(&v)) else {
            return missing("network", "Cannot read /proc/net/dev");
        };
        let now = Instant::now();
        let previous = self.network.replace((now, current.clone()));
        let mut s = base("network", "B/s", "/proc/net/dev");
        let Some((time, old)) = previous.filter(|(t, _)| now.duration_since(*t).as_secs() < 120)
        else {
            s.quality = Quality::WarmingUp as i32;
            s.detail = "Network rate needs two recent snapshots".into();
            return s;
        };
        let elapsed = now.duration_since(time).as_secs_f64();
        if elapsed < 0.001 {
            s.quality = Quality::WarmingUp as i32;
            return s;
        }
        let mut rx = 0;
        let mut tx = 0;
        for (name, (r, t)) in &current {
            if let Some((pr, pt)) = old.get(name) {
                // New interfaces/reset counters establish a new baseline, never a spike.
                if r >= pr && t >= pt {
                    rx += r - pr;
                    tx += t - pt;
                }
            }
        }
        s.value = rx as f64 / elapsed;
        s.values = vec![tx as f64 / elapsed];
        s.detail = format!(
            "RX/TX physical interfaces: {}",
            current.keys().cloned().collect::<Vec<_>>().join(",")
        );
        s
    }
}
fn base(id: &str, unit: &str, source: &str) -> Sample {
    Sample {
        metric_id: id.into(),
        unit: unit.into(),
        source: source.into(),
        quality: Quality::Valid as i32,
        ..Default::default()
    }
}
fn fps_value(value: f64, adapter: &str, path: &str, detail: &str) -> Sample {
    let mut sample = base("fps", "fps", &format!("{adapter}:{path}"));
    sample.value = value;
    sample.detail = detail.into();
    sample
}
fn parse_measured_fps(text: &str) -> Option<f64> {
    let token = if let Some((_, tail)) = text.split_once("fps:") {
        tail.split_whitespace().next()?
    } else {
        text.split_whitespace().next()?
    };
    let value = token
        .trim_matches(|c: char| !c.is_ascii_digit() && c != '.' && c != '-')
        .parse::<f64>()
        .ok()?;
    (value.is_finite() && value > 0.0 && value <= 1000.0).then_some(value)
}
fn parse_fpsgo(text: &str) -> Option<f64> {
    let lines: Vec<_> = text.lines().collect();
    let (header_index, name_column, fps_column) =
        lines.iter().enumerate().find_map(|(index, line)| {
            let columns: Vec<_> = line.split_whitespace().collect();
            let name = columns.iter().position(|column| *column == "name")?;
            let fps = columns.iter().position(|column| *column == "currentFPS")?;
            Some((index, name, fps))
        })?;
    let mut max = None::<f64>;
    for line in lines.iter().skip(header_index + 1) {
        let columns: Vec<_> = line.split_whitespace().collect();
        let Some(first) = columns.first() else {
            continue;
        };
        if columns.len() <= name_column.max(fps_column) || first.parse::<u32>().is_err() {
            continue;
        }
        // If a kernel build omits process-name data, fixed-column fallback can
        // accidentally read targetFPS. Reject numeric names for that reason.
        if columns[name_column].parse::<f64>().is_ok() {
            continue;
        }
        let Ok(value) = columns[fps_column]
            .trim_end_matches(|c: char| !c.is_ascii_digit() && c != '.' && c != '-')
            .parse::<f64>()
        else {
            continue;
        };
        if value.is_finite() && (0.0..=1000.0).contains(&value) {
            max = Some(max.map_or(value, |current| current.max(value)));
        }
    }
    // An intact table with no queueing process means no rendered frames, not a
    // failed read. Keep that distinction from an absent/disabled node.
    Some(max.unwrap_or(0.0))
}
fn missing(id: &str, detail: &str) -> Sample {
    Sample {
        metric_id: id.into(),
        detail: detail.into(),
        quality: Quality::Unavailable as i32,
        ..Default::default()
    }
}
fn parse_cpu(text: &str) -> BTreeMap<String, (u64, u64)> {
    text.lines()
        .filter_map(|line| {
            let mut fields = line.split_whitespace();
            let name = fields.next()?;
            if name != "cpu"
                && !name
                    .strip_prefix("cpu")
                    .is_some_and(|n| !n.is_empty() && n.chars().all(|c| c.is_ascii_digit()))
            {
                return None;
            }
            let values: Vec<u64> = fields
                .take(8)
                .map(str::parse)
                .collect::<Result<_, _>>()
                .ok()?;
            if values.len() < 4 {
                return None;
            }
            let total = values.iter().try_fold(0u64, |sum, &v| sum.checked_add(v))?;
            let idle = values[3].checked_add(*values.get(4).unwrap_or(&0))?;
            Some((name.into(), (total, idle)))
        })
        .collect()
}
fn cpu_delta(a: (u64, u64), b: (u64, u64)) -> Option<f64> {
    let total = b.0.checked_sub(a.0)?;
    let idle = b.1.checked_sub(a.1)?;
    if total == 0 || idle > total {
        return None;
    }
    Some((total - idle) as f64 / total as f64 * 100.0)
}
fn parse_usage(text: &str) -> Option<f64> {
    let first = text
        .split_whitespace()
        .next()?
        .trim_end_matches('%')
        .parse::<f64>()
        .ok()?;
    (first.is_finite() && (0.0..=100.0).contains(&first)).then_some(first)
}
fn parse_memory(text: &str) -> BTreeMap<String, u64> {
    text.lines()
        .filter_map(|line| {
            let (name, value) = line.split_once(':')?;
            Some((name.into(), value.split_whitespace().next()?.parse().ok()?))
        })
        .collect()
}
fn parse_network(text: &str) -> BTreeMap<String, (u64, u64)> {
    text.lines()
        .filter_map(|line| {
            let (name, fields) = line.split_once(':')?;
            let name = name.trim();
            if !["wlan", "rmnet", "ccmni", "eth", "enp"]
                .iter()
                .any(|prefix| name.starts_with(prefix))
            {
                return None;
            }
            // Qualcomm exposes both aggregate rmnet_ipa and data interfaces; only data interfaces count.
            if name == "rmnet_ipa0" || name.contains("vnd") {
                return None;
            }
            let values: Vec<_> = fields.split_whitespace().collect();
            Some((
                name.into(),
                (values.first()?.parse().ok()?, values.get(8)?.parse().ok()?),
            ))
        })
        .collect()
}
fn boottime_ms() -> u64 {
    #[cfg(any(target_os = "android", target_os = "linux"))]
    {
        let mut ts = libc::timespec {
            tv_sec: 0,
            tv_nsec: 0,
        };
        // SAFETY: the valid timespec is exclusively borrowed for the system call.
        if unsafe { libc::clock_gettime(libc::CLOCK_BOOTTIME, &mut ts) } == 0 {
            return ts.tv_sec as u64 * 1000 + ts.tv_nsec as u64 / 1_000_000;
        }
    }
    static START: std::sync::OnceLock<Instant> = std::sync::OnceLock::new();
    START.get_or_init(Instant::now).elapsed().as_millis() as u64
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn cpu_ignores_guest_double_count_and_preserves_idle_zero() {
        let a = parse_cpu("cpu 100 0 50 850 0 0 0 0 40 0\ncpu0 10 0 5 85 0 0 0 0\n");
        assert_eq!(a["cpu"], (1000, 850));
        assert_eq!(cpu_delta((1000, 850), (1100, 950)), Some(0.0));
        assert_eq!(cpu_delta((1000, 850), (1100, 900)), Some(50.0));
        assert_eq!(cpu_delta((1000, 850), (900, 800)), None);
    }
    #[test]
    fn gpu_parser_does_not_find_random_plausible_numbers() {
        assert_eq!(parse_usage("0 0 100"), Some(0.0));
        assert_eq!(parse_usage("45 100"), Some(45.0));
        assert_eq!(parse_usage("usage=invalid 54"), None);
        assert_eq!(parse_usage("101 5"), None);
    }
    #[test]
    fn fps_parsers_distinguish_mtk_app_rate_from_panel_rate() {
        let table = "tid bufID name currentFPS targetFPS FPS_margin\n19158 0x900 app.game 30 60 0\n19159 0x900 app.menu 52 60 0\ndfps_ceiling:60\n";
        assert_eq!(parse_fpsgo(table), Some(52.0));
        assert_eq!(
            parse_fpsgo("tid name currentFPS targetFPS\ndfps_ceiling:120\n"),
            Some(0.0)
        );
        assert_eq!(parse_fpsgo("not an fpsgo table"), None);
        assert_eq!(
            parse_measured_fps("fps: 59.8 duration:1000000 frame_count:60"),
            Some(59.8)
        );
        assert_eq!(
            parse_measured_fps("fps: 0.0 duration:1000000 frame_count:0"),
            None
        );
        assert_eq!(parse_measured_fps("120"), Some(120.0));
    }
    #[test]
    fn fps_reader_caches_mtk_node_then_falls_back_to_panel() {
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
        let first = collector.fps_sample();
        assert_eq!(first.value, 45.0);
        assert!(first.source.starts_with("mtk.fpsgo:"));
        fs::remove_file(&fpsgo).unwrap();
        // The vanished selected node is retried only after the lightweight probe interval.
        collector.fps_probe = Instant::now();
        let next = collector.fps_sample();
        assert_eq!(next.value, 59.5);
        assert!(next.source.starts_with("panel:"));
        fs::remove_dir_all(root).unwrap();
    }
    #[test]
    fn gpu_caches_working_nodes_reprobes_failures_and_preserves_zero() {
        let root = std::env::temp_dir().join(format!("stari-gpu-cache-{}", std::process::id()));
        let fallback = root.join("sys/class/devfreq/mtk-mali");
        let ged = root.join("sys/kernel/ged/hal");
        fs::create_dir_all(&fallback).unwrap();
        fs::create_dir_all(&ged).unwrap();
        fs::write(fallback.join("cur_freq"), "600000000").unwrap();
        fs::write(fallback.join("utilization"), "0 0 100").unwrap();
        let mut c = Collector::at(root.clone());
        let first = c.gpu_sample("mtk");
        assert!(first.has_usage && first.has_frequency);
        assert_eq!(first.value, 0.0);
        assert_eq!(first.maximum, 600.0);
        fs::write(ged.join("current_freqency"), "2 800000").unwrap();
        fs::write(ged.join("gpu_utilization"), "45 0 55").unwrap();
        // A healthy selected adapter is not scanned again every tick.
        assert_eq!(c.gpu_sample("mtk").maximum, 600.0);
        assert_eq!(c.gpu_sample("mtk").value, 0.0);
        fs::remove_file(fallback.join("cur_freq")).unwrap();
        fs::remove_file(fallback.join("utilization")).unwrap();
        let recovered = c.gpu_sample("mtk");
        assert_eq!(recovered.maximum, 800.0);
        assert_eq!(recovered.value, 45.0);
        assert!(recovered.source.contains("current_freqency"));
        fs::write(ged.join("current_freqency"), "random 600000").unwrap();
        let malformed = c.gpu_sample("mtk");
        assert!(!malformed.has_frequency && malformed.has_usage);
        // Changing profile discards previously selected vendor adapters.
        assert_eq!(
            c.gpu_sample("qualcomm").quality,
            Quality::Unavailable as i32
        );
        fs::remove_dir_all(root).unwrap();
    }
    #[test]
    fn gpu_missing_adapters_back_off_and_recover_on_probe_deadline() {
        let root = std::env::temp_dir().join(format!("stari-gpu-backoff-{}", std::process::id()));
        let ged = root.join("sys/kernel/ged/hal");
        fs::create_dir_all(&ged).unwrap();
        let mut c = Collector::at(root.clone());
        assert_eq!(c.gpu_sample("mtk").quality, Quality::Unavailable as i32);
        fs::write(ged.join("gpu_utilization"), "0").unwrap();
        assert!(!c.gpu_sample("mtk").has_usage);
        c.gpu_probe_usage = Instant::now();
        let available = c.gpu_sample("mtk");
        assert!(available.has_usage && !available.has_frequency);
        assert_eq!(available.value, 0.0);
        fs::remove_dir_all(root).unwrap();
    }
    #[test]
    fn physical_network_excludes_vpn_loopback_and_aggregate() {
        let n = parse_network(
            "lo: 300 0 0 0 0 0 0 0 300\ntun0: 500 0 0 0 0 0 0 0 500\nwlan0: 100 0 0 0 0 0 0 0 200\nrmnet_ipa0: 100 0 0 0 0 0 0 0 200\n",
        );
        assert_eq!(n.len(), 1);
        assert_eq!(n["wlan0"], (100, 200));
    }
    #[test]
    fn battery_fixed_units_direction_and_missing_differ_from_zero() {
        let root = std::env::temp_dir().join(format!("stari-readers-{}", std::process::id()));
        let dir = root.join("sys/class/power_supply/battery");
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("status"), "Discharging").unwrap();
        fs::write(dir.join("current_now"), "1500000").unwrap();
        fs::write(dir.join("voltage_now"), "4000000").unwrap();
        fs::write(dir.join("temp"), "325").unwrap();
        let mut c = Collector::at(root.clone());
        assert_eq!(c.battery_sample("battery_power", 2.0).value, -12.0);
        assert_eq!(c.battery_sample("battery_temperature", 1.0).value, 32.5);
        fs::write(dir.join("current_now"), "0").unwrap();
        assert_eq!(
            c.battery_sample("battery_current", 1.0).quality,
            Quality::Valid as i32
        );
        fs::remove_file(dir.join("current_now")).unwrap();
        assert_eq!(
            c.battery_sample("battery_current", 1.0).quality,
            Quality::Unavailable as i32
        );
        let s = c.sample(&["fps".into()], "auto", 1.0);
        assert_eq!(s[0].quality, 0);
        fs::remove_dir_all(root).unwrap();
    }
}
