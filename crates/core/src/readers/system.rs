use super::{Collector, base, missing};
use stari_protocol::wire::{Quality, Sample};
use std::{collections::BTreeMap, time::Instant};

#[derive(Default)]
pub(super) struct MemoryCounters {
    ram_total: Option<u64>,
    ram_available: Option<u64>,
    swap_total: Option<u64>,
    swap_free: Option<u64>,
}

impl Collector {
    pub(super) fn network_available(&self) -> bool {
        self.read("/proc/net/dev")
            .is_ok_and(|text| !parse_network(&text).is_empty())
    }

    pub(super) fn memory_sample(id: &str, fields: Option<&MemoryCounters>) -> Sample {
        let Some(fields) = fields else {
            return missing(id, "Cannot read /proc/meminfo");
        };
        let (total, free) = if id == "ram" {
            (fields.ram_total, fields.ram_available)
        } else {
            (fields.swap_total, fields.swap_free)
        };
        let (Some(total), Some(free)) = (total, free) else {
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
    pub(super) fn network_sample(&mut self) -> Sample {
        let Some(current) = self.read("/proc/net/dev").ok().map(|v| parse_network(&v)) else {
            return missing("network", "Cannot read /proc/net/dev");
        };
        if current.is_empty() {
            self.network = None;
            return missing(
                "network",
                "No recognized Wi-Fi, mobile data or Ethernet interfaces in /proc/net/dev",
            );
        }
        let now = Instant::now();
        let previous = self.network.take();
        let current = &self.network.insert((now, current)).1;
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
        let mut bytes = None;
        for (name, (r, t)) in current {
            if let Some((pr, pt)) = old.get(name) {
                // New interfaces/reset counters establish a new baseline, never a spike.
                if r >= pr && t >= pt {
                    let (rx, tx) = bytes.get_or_insert((0u64, 0u64));
                    *rx += r - pr;
                    *tx += t - pt;
                }
            }
        }
        let Some((rx, tx)) = bytes else {
            s.quality = Quality::WarmingUp as i32;
            s.detail = "Network interfaces changed or their byte counters reset".into();
            return s;
        };
        s.value = rx as f64 / elapsed;
        s.values = vec![tx as f64 / elapsed];
        s.detail = format!(
            "RX/TX physical interfaces: {}",
            current.keys().cloned().collect::<Vec<_>>().join(",")
        );
        s
    }
}

pub(super) fn parse_memory(text: &str) -> MemoryCounters {
    let mut counters = MemoryCounters::default();
    for line in text.lines() {
        let Some((name, value)) = line.split_once(':') else {
            continue;
        };
        let counter = match name {
            "MemTotal" => &mut counters.ram_total,
            "MemAvailable" => &mut counters.ram_available,
            "SwapTotal" => &mut counters.swap_total,
            "SwapFree" => &mut counters.swap_free,
            _ => continue,
        };
        if let Some(value) = value.split_whitespace().next().and_then(|v| v.parse().ok()) {
            *counter = Some(value);
        }
    }
    counters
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
            let mut fields = fields.split_whitespace();
            let rx = fields.next()?.parse().ok()?;
            let tx = fields.nth(7)?.parse().ok()?;
            Some((name.into(), (rx, tx)))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn memory_requires_separate_ram_and_swap_counters() {
        let counters = parse_memory(
            "MemTotal: 1024 kB\nMemFree: 512 kB\nMemAvailable: 256 kB\nSwapTotal: 0 kB\nSwapFree: 0 kB",
        );
        let ram = Collector::memory_sample("ram", Some(&counters));
        assert_eq!(ram.value, 75.0);
        assert_eq!(ram.maximum, 1024.0 * 1024.0);
        let swap = Collector::memory_sample("swap", Some(&counters));
        assert_eq!(swap.quality, Quality::Valid as i32);
        assert_eq!(swap.value, 0.0);

        let incomplete = parse_memory("MemTotal: 1024 kB\nMemFree: 512 kB");
        let ram = Collector::memory_sample("ram", Some(&incomplete));
        assert_eq!(ram.quality, Quality::Unavailable as i32);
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
    fn network_distinguishes_no_interface_a_reset_and_real_zero() {
        let root = std::env::temp_dir().join(format!("stari-network-{}", std::process::id()));
        let directory = root.join("proc/net");
        std::fs::create_dir_all(&directory).unwrap();
        let dev = directory.join("dev");
        let mut collector = Collector::at(root.clone());
        std::fs::write(&dev, "tun0: 100 0 0 0 0 0 0 0 100").unwrap();
        assert_eq!(
            collector.network_sample().quality,
            Quality::Unavailable as i32
        );
        std::fs::write(&dev, "wlan0: 100 0 0 0 0 0 0 0 100").unwrap();
        assert_eq!(
            collector.network_sample().quality,
            Quality::WarmingUp as i32
        );
        let make_recent = |collector: &mut Collector| {
            collector.network.as_mut().unwrap().0 =
                Instant::now() - std::time::Duration::from_secs(1);
        };
        make_recent(&mut collector);
        let idle = collector.network_sample();
        assert_eq!(idle.quality, Quality::Valid as i32);
        assert_eq!(idle.value, 0.0);
        std::fs::write(&dev, "wlan0: 0 0 0 0 0 0 0 0 0").unwrap();
        make_recent(&mut collector);
        assert_eq!(
            collector.network_sample().quality,
            Quality::WarmingUp as i32
        );
        std::fs::remove_dir_all(root).unwrap();
    }
}
