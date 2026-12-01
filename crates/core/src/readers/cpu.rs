use super::{Collector, base, missing};
use stari_protocol::wire::{Quality, Sample};
use std::{collections::BTreeMap, time::Instant};

#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
enum ThermalSource {
    Cpu,
    Soc,
}

pub(super) struct ThermalZone {
    source: ThermalSource,
    kind: String,
    path: String,
}

fn thermal_source(kind: &str) -> Option<ThermalSource> {
    let tokens = || kind.split(|character: char| !character.is_ascii_alphanumeric());
    let matches = |token: &str, prefix: &str| {
        token
            .strip_prefix(prefix)
            .is_some_and(|suffix| suffix.bytes().all(|byte| byte.is_ascii_digit()))
    };
    if tokens().any(|token| {
        matches!(
            token,
            "battery"
                | "batt"
                | "skin"
                | "shell"
                | "charger"
                | "pmic"
                | "emul"
                | "throttle"
                | "trip"
                | "isense"
        ) || ["gpu", "modem", "ddr"]
            .iter()
            .any(|prefix| matches(token, prefix))
    }) {
        return None;
    }
    if tokens().any(|token| {
        ["cpu", "cpuss", "cluster", "mtktscpu"]
            .iter()
            .any(|prefix| matches(token, prefix))
    }) {
        Some(ThermalSource::Cpu)
    } else if tokens().any(|token| matches(token, "soc")) {
        Some(ThermalSource::Soc)
    } else {
        None
    }
}

impl Collector {
    pub(super) fn discover_cpu(&mut self) {
        let cpu_root = "/sys/devices/system/cpu";
        let policy_root = format!("{cpu_root}/cpufreq");
        self.cpu_policies = self.discover_frequency(&policy_root, "policy", "scaling_cur_freq");
        self.cpu_freq = self.discover_frequency(cpu_root, "cpu", "cpufreq/scaling_cur_freq");
        for entry in self.entries("/sys/class/thermal") {
            let name = entry.file_name().to_string_lossy().to_string();
            if !name.starts_with("thermal_zone") {
                continue;
            }
            let base = format!("/sys/class/thermal/{name}");
            let kind = self
                .read(&format!("{base}/type"))
                .unwrap_or_default()
                .trim()
                .to_ascii_lowercase();
            if let Some(source) = thermal_source(&kind) {
                self.thermal.push(ThermalZone {
                    source,
                    kind,
                    path: format!("{base}/temp"),
                });
            }
        }
        self.thermal
            .sort_unstable_by(|a, b| a.source.cmp(&b.source).then_with(|| b.path.cmp(&a.path)));
    }

    fn discover_frequency(&self, directory: &str, prefix: &str, suffix: &str) -> Vec<String> {
        self.entries(directory)
            .into_iter()
            .filter_map(|entry| {
                let name = entry.file_name();
                let name = name.to_str()?;
                let id = name.strip_prefix(prefix)?.parse::<u32>().ok()?;
                Some(format!("{directory}/{prefix}{id}/{suffix}"))
            })
            .collect()
    }

    fn frequency_range(&self, paths: &[String]) -> Option<(f64, f64)> {
        let mut frequencies = paths
            .iter()
            .filter_map(|path| self.number(path))
            .filter(|value| *value > 0.0 && *value < 20_000_000.0)
            .map(|value| value / 1000.0);
        let first = frequencies.next()?;
        Some(frequencies.fold((first, first), |(min, max), value| {
            (min.min(value), max.max(value))
        }))
    }

    pub(super) fn cpu_sample(&mut self) -> Sample {
        let text = match self.read("/proc/stat") {
            Ok(v) => v,
            Err(e) => return missing("cpu", &e.to_string()),
        };
        let current = parse_cpu(&text);
        if current.is_empty() {
            return missing("cpu", "Malformed /proc/stat");
        }
        let now = Instant::now();
        let previous = self.cpu.take();
        let current = &self.cpu.insert((now, current)).1;
        let mut s = base("cpu", "%", "/proc/stat");
        s.text = format!(
            "{} cores",
            current.len() - usize::from(current.contains_key(&None))
        );
        if let Some((_, old)) = previous.filter(|(t, _)| now.duration_since(*t).as_secs() < 120) {
            if let (Some(&a), Some(&b)) = (old.get(&None), current.get(&None))
                && let Some(v) = cpu_delta(a, b)
            {
                s.value = v;
                s.has_usage = true;
            }
            s.values = current
                .iter()
                .filter(|(core, _)| core.is_some())
                .map(|(core, &next)| old.get(core).and_then(|&prev| cpu_delta(prev, next)))
                .collect::<Option<Vec<_>>>()
                .unwrap_or_default();
        }
        if let Some((minimum, maximum)) = self
            .frequency_range(&self.cpu_policies)
            .or_else(|| self.frequency_range(&self.cpu_freq))
        {
            s.minimum = minimum;
            s.maximum = maximum;
            s.has_frequency = true;
        }
        if !s.has_usage && !s.has_frequency {
            s.quality = Quality::WarmingUp as i32;
        }
        if !s.has_usage {
            s.detail =
                "CPU usage needs two progressing snapshots; stale baselines discarded".into();
        }
        s
    }
    pub(super) fn temperature_sample(&self) -> Sample {
        let highest = self
            .thermal
            .chunk_by(|a, b| a.source == b.source)
            .find_map(|zones| {
                zones
                    .iter()
                    .filter_map(|zone| self.number(&zone.path).map(|value| (value / 1000.0, zone)))
                    .filter(|(value, _)| (-50.0..=200.0).contains(value))
                    .max_by(|a, b| a.0.total_cmp(&b.0))
            });
        let Some((value, zone)) = highest else {
            return missing(
                "cpu_temperature",
                "No readable identified CPU/SoC thermal zone",
            );
        };
        let mut s = base("cpu_temperature", "°C", &zone.path);
        s.value = value;
        let source = match zone.source {
            ThermalSource::Cpu => "CPU peak",
            ThermalSource::Soc => "SoC fallback",
        };
        s.detail = format!(
            "{source}; thermal zone type={}; millidegrees Celsius",
            zone.kind
        );
        s
    }
}

fn parse_cpu(text: &str) -> BTreeMap<Option<u32>, (u64, u64)> {
    text.lines()
        .filter_map(|line| {
            let mut fields = line.split_whitespace();
            let suffix = fields.next()?.strip_prefix("cpu")?;
            let core = if suffix.is_empty() {
                None
            } else {
                Some(suffix.parse().ok()?)
            };
            let mut values = [0u64; 8];
            for value in &mut values[..4] {
                *value = fields.next()?.parse().ok()?;
            }
            for (value, field) in values[4..].iter_mut().zip(fields) {
                *value = field.parse().ok()?;
            }
            let total = values.iter().try_fold(0u64, |sum, &v| sum.checked_add(v))?;
            let idle = values[3].checked_add(values[4])?;
            Some((core, (total, idle)))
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

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;

    #[test]
    fn temperature_prefers_identified_cpu_then_soc_and_ignores_generic_tsens() {
        let root = std::env::temp_dir().join(format!("stari-cpu-thermal-{}", std::process::id()));
        let thermal = root.join("sys/class/thermal");
        for (index, kind, temperature) in [
            (0, "tsens_tz_sensor7", "95000"),
            (1, "cpu-0-0-usr", "42000"),
            (2, "cpu4-thermal", "53000"),
            (3, "soc-thermal", "73000"),
            (4, "soc-gpu0", "91000"),
            (5, "mtktscpu", "51000"),
        ] {
            let zone = thermal.join(format!("thermal_zone{index}"));
            fs::create_dir_all(&zone).unwrap();
            fs::write(zone.join("type"), format!("{kind}\n")).unwrap();
            fs::write(zone.join("temp"), temperature).unwrap();
        }
        let collector = Collector::at(root.clone());
        let sample = collector.temperature_sample();
        assert_eq!(sample.value, 53.0);
        assert!(sample.detail.contains("type=cpu4-thermal;"));

        fs::write(thermal.join("thermal_zone1/temp"), "95000").unwrap();
        assert_eq!(collector.temperature_sample().value, 95.0);

        for index in [1, 2, 5] {
            fs::remove_file(thermal.join(format!("thermal_zone{index}/temp"))).unwrap();
        }
        let sample = collector.temperature_sample();
        assert_eq!(sample.value, 73.0);
        assert!(sample.detail.contains("SoC fallback"));

        fs::remove_file(thermal.join("thermal_zone3/temp")).unwrap();
        assert_eq!(
            collector.temperature_sample().quality,
            Quality::Unavailable as i32
        );
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn cpu_ignores_guest_double_count_and_preserves_idle_zero() {
        let a = parse_cpu(
            "cpu 100 0 50 850 0 0 0 0 40 0\ncpu10 20 0 5 75\ncpu2 15 0 5 80\ncpu0 10 0 5 85\n",
        );
        assert_eq!(a[&None], (1000, 850));
        assert!(a.keys().copied().eq([None, Some(0), Some(2), Some(10)]));
        assert_eq!(cpu_delta((1000, 850), (1100, 950)), Some(0.0));
        assert_eq!(cpu_delta((1000, 850), (1100, 900)), Some(50.0));
        assert_eq!(cpu_delta((1000, 850), (900, 800)), None);
    }

    #[test]
    fn reads_cpufreq_by_policy_and_uses_core_nodes_if_policies_are_unreadable() {
        let root = std::env::temp_dir().join(format!("stari-policy-{}", std::process::id()));
        let cpu_root = root.join("sys/devices/system/cpu");
        let little = cpu_root.join("cpufreq/policy0");
        let big = cpu_root.join("cpufreq/policy4");
        let core = cpu_root.join("cpu0/cpufreq");
        for dir in [&little, &big, &core, &root.join("proc")] {
            fs::create_dir_all(dir).unwrap();
        }
        let filename = "scaling_cur_freq";
        fs::write(little.join(filename), "500000").unwrap();
        fs::write(big.join(filename), "2100000").unwrap();
        fs::write(core.join(filename), "700000").unwrap();
        fs::write(root.join("proc/stat"), "cpu 10 0 20 70\n").unwrap();
        let mut collector = Collector::at(root.clone());
        let sample = collector.cpu_sample();
        assert_eq!((sample.minimum, sample.maximum), (500.0, 2100.0));
        fs::remove_file(little.join(filename)).unwrap();
        fs::remove_file(big.join(filename)).unwrap();
        let sample = collector.cpu_sample();
        assert_eq!((sample.minimum, sample.maximum), (700.0, 700.0));
        fs::remove_dir_all(root).unwrap();
    }
}
