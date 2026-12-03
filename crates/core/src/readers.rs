mod battery;
mod cpu;
mod fps;
mod gpu;
mod system;

use battery::BatteryReadings;
use gpu::GpuVendor;
use stari_protocol::wire::{Capability, Quality, Sample};
use std::{
    cell::OnceCell,
    collections::BTreeMap,
    fs,
    io::{self, Read},
    path::PathBuf,
    time::Instant,
};
use system::parse_memory;

// All paths are fixed or discovered beneath known kernel class directories. No
// caller-supplied path, subprocess, recursive scan or settings write is permitted.
type CounterSnapshot<K> = Option<(Instant, BTreeMap<K, (u64, u64)>)>;

pub struct Collector {
    root: PathBuf,
    cpu: CounterSnapshot<Option<u32>>,
    network: CounterSnapshot<String>,
    gpu_freq: Vec<(String, f64, GpuVendor)>,
    gpu_usage: Vec<(String, GpuVendor)>,
    gpu_profile: String,
    gpu_selected_freq: Option<usize>,
    gpu_selected_usage: Option<usize>,
    gpu_probe_freq: Instant,
    gpu_probe_usage: Instant,
    fpsgo_paths: Vec<String>,
    panel_fps_paths: Vec<String>,
    fpsgo_selected: Option<usize>,
    fpsgo_foreground: String,
    panel_fps_selected: Option<usize>,
    fps_probe: Instant,
    thermal: Vec<cpu::ThermalZone>,
    cpu_freq: Vec<String>,
    cpu_policies: Vec<String>,
    battery_supplies: Vec<String>,
    battery_current_units: BTreeMap<String, bool>,
}

#[derive(Clone, Copy)]
pub enum ReaderGroup {
    Basic,
    Hardware,
    Fps,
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
        Self::with_group(root, None)
    }
    pub fn for_group(group: ReaderGroup) -> Self {
        Self::with_group(PathBuf::from("/"), Some(group))
    }
    fn with_group(root: PathBuf, group: Option<ReaderGroup>) -> Self {
        let mut c = Self {
            root,
            cpu: None,
            network: None,
            gpu_freq: vec![
                ("/sys/kernel/ged/hal/current_freqency".into(), 1000.0, GpuVendor::MediaTek),
                ("/sys/class/kgsl/kgsl-3d0/clock_mhz".into(), 1.0, GpuVendor::Qualcomm),
                (
                    "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq".into(),
                    1_000_000.0,
                    GpuVendor::Qualcomm,
                ),
                (
                    "/sys/class/kgsl/kgsl-3d0/cur_gpu_clock_freq".into(),
                    1_000_000.0,
                    GpuVendor::Qualcomm,
                ),
            ],
            gpu_usage: vec![
                ("/sys/kernel/ged/hal/gpu_utilization".into(), GpuVendor::MediaTek),
                ("/sys/module/ged/parameters/gpu_loading".into(), GpuVendor::MediaTek),
                ("/proc/mtk_mali/utilization".into(), GpuVendor::MediaTek),
                ("/sys/kernel/debug/ged/hal/gpu_utilization".into(), GpuVendor::MediaTek),
                ("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage".into(), GpuVendor::Qualcomm),
                ("/sys/class/kgsl/kgsl-3d0/gpu_load".into(), GpuVendor::Qualcomm),
                ("/proc/mali/utilization".into(), GpuVendor::Generic),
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
            fpsgo_foreground: String::new(),
            panel_fps_selected: None,
            fps_probe: Instant::now(),
            thermal: vec![],
            cpu_freq: vec![],
            cpu_policies: vec![],
            battery_supplies: vec![],
            battery_current_units: BTreeMap::new(),
        };
        if group.is_none() || matches!(group, Some(ReaderGroup::Hardware)) {
            c.discover_gpu();
            c.discover_cpu();
            c.discover_batteries();
        }
        if group.is_none() || matches!(group, Some(ReaderGroup::Fps)) {
            c.discover_panels();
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

    pub fn capabilities(&mut self) -> Vec<Capability> {
        let memory_available = self.read("/proc/meminfo").is_ok();
        let battery = BatteryReadings::with_current_unit(Some(false));
        crate::metric_ids().iter().map(|id| {
            let (available, source, detail) = match *id {
                "cpu" => (self.read("/proc/stat").is_ok(), "/proc/stat", "CPU usage deltas; frequency from cpufreq kHz"),
                "gpu" => (self.gpu_available(), "GPU kernel nodes", "Selected readable adapter; usage and frequency have separate availability"),
                "ram" | "swap" => (memory_available, "/proc/meminfo", "MemAvailable / SwapFree"),
                "network" => (self.network_available(), "/proc/net/dev", "Physical Wi-Fi/mobile/ethernet interfaces; excludes loopback/VPN to avoid double counting"),
                "cpu_temperature" => (!self.thermal.is_empty(), "thermal_zone", "Uses identified CPU sensors first; falls back to identified SoC sensors"),
                "fps" => (
                    self.fpsgo_paths.iter().any(|p| self.read(p).is_ok()),
                    "Framework task / MTK FPSGO",
                    "Panel FPS and SurfaceFlinger TimeStats can be selected in Settings",
                ),
                "time" | "date" => (true, "display local clock", "Rendered locally without hardware sampling"),
                _ => {
                    let probe = self.battery_sample(id, 1.0, &battery);
                    let available = probe.quality == Quality::Valid as i32;
                    return Capability {
                        metric_id: (*id).into(),
                        available,
                        source: if probe.source.is_empty() { "power_supply ABI".into() } else { probe.source },
                        detail: if available { "Detected from power_supply at backend startup".into() } else { probe.detail },
                    };
                }
            };
            Capability { metric_id: (*id).into(), available, source: source.into(), detail: detail.into() }
        }).collect()
    }

    pub fn sample(
        &mut self,
        ids: &[String],
        profile: &str,
        power_multiplier: f64,
        battery_current_milliamps: Option<bool>,
        fps_source: &str,
        foreground: Option<&str>,
    ) -> Vec<Sample> {
        let memory = OnceCell::new();
        let battery = BatteryReadings::with_current_unit(battery_current_milliamps);
        ids.iter()
            .map(|id| {
                let mut sample = match id.as_str() {
                    "cpu" => self.cpu_sample(),
                    "gpu" => self.gpu_sample(profile),
                    "ram" | "swap" => {
                        let fields = memory.get_or_init(|| {
                            self.read("/proc/meminfo")
                                .ok()
                                .map(|text| parse_memory(&text))
                        });
                        Self::memory_sample(id, fields.as_ref())
                    }
                    "network" => self.network_sample(),
                    "cpu_temperature" => self.temperature_sample(),
                    "battery_temperature"
                    | "battery_voltage"
                    | "battery_current"
                    | "battery_power"
                    | "battery_level" => self.battery_sample(id, power_multiplier, &battery),
                    "fps" if fps_source == "panel" => self.panel_sample(false),
                    "fps" if fps_source == "timestats" => {
                        missing("fps", "Waiting for foreground layers")
                    }
                    "fps" if fps_source != "task" => self.fps_sample(foreground, false),
                    "fps" => missing("fps", "Waiting for SystemUI task FPS"),
                    _ => missing(id, "Rendered locally or unsupported metric"),
                };
                sample.boottime_ms = boottime_ms();
                sample
            })
            .collect()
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
fn missing(id: &str, detail: &str) -> Sample {
    Sample {
        metric_id: id.into(),
        unit: if id == "fps" {
            "fps".into()
        } else {
            String::new()
        },
        detail: detail.into(),
        quality: Quality::Unavailable as i32,
        ..Default::default()
    }
}
pub fn boottime_ms() -> u64 {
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
