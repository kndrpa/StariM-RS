use super::{Collector, base, missing};
use stari_protocol::wire::Sample;
use std::time::{Duration, Instant};

#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum GpuVendor {
    MediaTek,
    Qualcomm,
    Generic,
}

const GED_FREQUENCY: &str = "/sys/kernel/ged/hal/current_freqency";
const GED_UTILIZATION: &str = "/sys/kernel/ged/hal/gpu_utilization";
const GED_LOADING: &str = "/sys/module/ged/parameters/gpu_loading";
const GED_DEBUG_UTILIZATION: &str = "/sys/kernel/debug/ged/hal/gpu_utilization";
const MALI_UTILIZATION: &str = "/proc/mali/utilization";
const MTK_MALI_UTILIZATION: &str = "/proc/mtk_mali/utilization";
const KGSL_CLOCK_MHZ: &str = "/sys/class/kgsl/kgsl-3d0/clock_mhz";
const KGSL_DEVFREQ: &str = "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq";
const KGSL_CLOCK_HZ: &str = "/sys/class/kgsl/kgsl-3d0/cur_gpu_clock_freq";
const KGSL_BUSY: &str = "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage";
const KGSL_LOAD: &str = "/sys/class/kgsl/kgsl-3d0/gpu_load";

pub(super) const GPU_FREQUENCY_PATHS: &[(&str, f64, GpuVendor)] = &[
    (GED_FREQUENCY, 1000.0, GpuVendor::MediaTek),
    (KGSL_CLOCK_MHZ, 1.0, GpuVendor::Qualcomm),
    (KGSL_DEVFREQ, 1_000_000.0, GpuVendor::Qualcomm),
    (KGSL_CLOCK_HZ, 1_000_000.0, GpuVendor::Qualcomm),
];
pub(super) const GPU_USAGE_PATHS: &[(&str, GpuVendor)] = &[
    (GED_UTILIZATION, GpuVendor::MediaTek),
    (GED_LOADING, GpuVendor::MediaTek),
    (MTK_MALI_UTILIZATION, GpuVendor::MediaTek),
    (GED_DEBUG_UTILIZATION, GpuVendor::MediaTek),
    (KGSL_BUSY, GpuVendor::Qualcomm),
    (KGSL_LOAD, GpuVendor::Qualcomm),
    (MALI_UTILIZATION, GpuVendor::Generic),
];

// Keep evidence from earlier candidates if a later kernel read times out.
pub(super) const GPU_DIAGNOSTIC_PATHS: &[&str] = &[
    GED_FREQUENCY,
    GED_UTILIZATION,
    GED_LOADING,
    GED_DEBUG_UTILIZATION,
    MALI_UTILIZATION,
    MTK_MALI_UTILIZATION,
    KGSL_CLOCK_MHZ,
    KGSL_DEVFREQ,
    KGSL_CLOCK_HZ,
    KGSL_BUSY,
    KGSL_LOAD,
];

impl GpuVendor {
    fn allowed(self, profile: &str) -> bool {
        matches!(
            (self, profile),
            (_, "auto")
                | (Self::Generic, _)
                | (Self::MediaTek, "mtk")
                | (Self::Qualcomm, "qualcomm")
        )
    }
}

impl Collector {
    pub(super) fn discover_gpu(&mut self) {
        for entry in self.entries("/sys/class/devfreq") {
            let name = entry.file_name().to_string_lossy().to_string();
            let kind = name.to_ascii_lowercase();
            // GPU bandwidth and bus monitors can have devfreq nodes with the same names as the GPU.
            if ["bw", "bus", "bandwidth"]
                .iter()
                .any(|marker| kind.contains(marker))
            {
                continue;
            }
            if kind.contains("gpu") || kind.contains("mali") || kind.contains("kgsl") {
                let base = format!("/sys/class/devfreq/{name}");
                let vendor = if kind.contains("kgsl") {
                    GpuVendor::Qualcomm
                } else if kind.contains("mtk") || kind.contains("mediatek") {
                    GpuVendor::MediaTek
                } else {
                    GpuVendor::Generic
                };
                self.gpu_freq
                    .push((format!("{base}/cur_freq"), 1_000_000.0, vendor));
                self.gpu_usage.push((format!("{base}/load"), vendor));
                self.gpu_usage.push((format!("{base}/utilization"), vendor));
                self.gpu_usage.push((format!("{base}/gpu_loading"), vendor));
            }
        }
        self.gpu_freq
            .sort_by_key(|(_, _, vendor)| *vendor == GpuVendor::Generic);
        self.gpu_usage
            .sort_by_key(|(_, vendor)| *vendor == GpuVendor::Generic);
    }

    pub(super) fn gpu_available(&self) -> bool {
        (0..self.gpu_freq.len()).any(|index| self.gpu_freq_at(index).is_some())
            || (0..self.gpu_usage.len()).any(|index| self.gpu_usage_at(index).is_some())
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
                    let mut fields = v.split_whitespace();
                    fields.next()?.parse::<u32>().ok()?;
                    let frequency = fields.next()?.parse::<f64>().ok()?;
                    fields.next().is_none().then_some(frequency)
                } else {
                    v.trim().parse::<f64>().ok()
                }
            })
            .map(|v| v / divisor)
            .filter(|v| v.is_finite() && (0.0..=5000.0).contains(v))
    }
    pub(super) fn gpu_sample(&mut self, profile: &str) -> Sample {
        let mut s = base("gpu", "%", "GPU adapter");
        let now = Instant::now();
        if self.gpu_profile != profile {
            self.gpu_profile = profile.into();
            self.gpu_selected_freq = None;
            self.gpu_selected_usage = None;
            self.gpu_probe_freq = now;
            self.gpu_probe_usage = now;
        }
        let mut usage = self
            .gpu_selected_usage
            .and_then(|i| self.gpu_usage_at(i).map(|v| (i, v)));
        if usage.is_none() && (self.gpu_selected_usage.is_some() || now >= self.gpu_probe_usage) {
            usage = self
                .gpu_usage
                .iter()
                .enumerate()
                .filter(|(index, (_, vendor))| {
                    Some(*index) != self.gpu_selected_usage && vendor.allowed(profile)
                })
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
                .filter(|(index, (_, _, vendor))| {
                    Some(*index) != self.gpu_selected_freq && vendor.allowed(profile)
                })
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

#[cfg(test)]
mod tests {
    use super::*;
    use stari_protocol::wire::Quality;
    use std::fs;
    #[test]
    fn gpu_parser_does_not_find_random_plausible_numbers() {
        assert_eq!(parse_usage("0 0 100"), Some(0.0));
        assert_eq!(parse_usage("45 100"), Some(45.0));
        assert_eq!(parse_usage("usage=invalid 54"), None);
        assert_eq!(parse_usage("101 5"), None);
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
    fn gpu_vendor_modes_prefer_vendor_nodes_and_can_use_generic_devfreq() {
        let root = std::env::temp_dir().join(format!("stari-gpu-vendors-{}", std::process::id()));
        let generic = root.join("sys/class/devfreq/123.gpu");
        let bandwidth = root.join("sys/class/devfreq/gpubw");
        let qualcomm = root.join("sys/class/kgsl/kgsl-3d0");
        fs::create_dir_all(&generic).unwrap();
        fs::create_dir_all(&bandwidth).unwrap();
        fs::create_dir_all(&qualcomm).unwrap();
        fs::write(generic.join("cur_freq"), "500000000").unwrap();
        fs::write(generic.join("load"), "31").unwrap();
        fs::write(bandwidth.join("cur_freq"), "900000000").unwrap();
        fs::write(bandwidth.join("load"), "75").unwrap();
        fs::write(qualcomm.join("clock_mhz"), "750").unwrap();
        let mut collector = Collector::at(root.clone());
        let adreno = collector.gpu_sample("qualcomm");
        assert_eq!((adreno.maximum, adreno.value), (750.0, 31.0));
        let portable = collector.gpu_sample("mtk");
        assert_eq!((portable.maximum, portable.value), (500.0, 31.0));
        fs::write(generic.join("cur_freq"), "invalid").unwrap();
        fs::write(generic.join("load"), "invalid").unwrap();
        fs::write(qualcomm.join("clock_mhz"), "invalid").unwrap();
        assert!(!collector.gpu_available());
        fs::remove_dir_all(root).unwrap();
    }
}
