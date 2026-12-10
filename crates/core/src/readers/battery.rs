use super::{Collector, base, entries_at, missing, read_at};
use stari_protocol::wire::Sample;
use std::{cell::OnceCell, ops::RangeInclusive, path::Path};

const POWER_SUPPLY: &str = "/sys/class/power_supply";
const BATTERY: &str = "/sys/class/power_supply/battery";
const BMS: &str = "/sys/class/power_supply/bms";
const VOLTAGE_UV: RangeInclusive<f64> = 0.0..=20_000_000.0;

#[derive(Default)]
pub(super) struct BatteryReadings {
    temperature: OnceCell<Option<(f64, String)>>,
    voltage: OnceCell<Option<(f64, String)>>,
    level: OnceCell<Option<(f64, String)>>,
    current_milliamps: Option<bool>,
    current: OnceCell<Option<CurrentReading>>,
}

impl BatteryReadings {
    pub(super) fn with_current_unit(current_milliamps: Option<bool>) -> Self {
        Self {
            current_milliamps,
            ..Self::default()
        }
    }
}

struct CurrentReading {
    raw: f64,
    path: String,
    status: Option<(String, String)>,
}

/// Internal battery directories in the order used by the sampler.
pub fn battery_supplies(root: &Path) -> Vec<String> {
    let device_scoped =
        |base: &str| read_at(root, &format!("{base}/scope")).is_ok_and(|v| v.trim() == "Device");
    let mut internal: Vec<_> = entries_at(root, POWER_SUPPLY)
        .into_iter()
        .filter_map(|entry| {
            let name = entry.file_name();
            let name = name.to_str()?;
            if matches!(name, "battery" | "bms") {
                return None;
            }
            let base = format!("{POWER_SUPPLY}/{name}");
            (read_at(root, &format!("{base}/type")).is_ok_and(|v| v.trim() == "Battery")
                && !device_scoped(&base))
            .then_some(base)
        })
        .collect();
    internal.sort_unstable();
    [BATTERY, BMS]
        .into_iter()
        .filter(|base| !device_scoped(base))
        .map(String::from)
        .chain(internal)
        .collect()
}

impl Collector {
    pub(super) fn discover_batteries(&mut self) {
        self.battery_supplies = battery_supplies(&self.root);
    }

    fn battery_value(
        &self,
        field: &str,
        range: RangeInclusive<f64>,
        paired_supply: Option<&str>,
    ) -> Option<(f64, String)> {
        self.battery_supplies
            .iter()
            .filter(|supply| paired_supply.is_none_or(|paired| same_battery(paired, supply)))
            .find_map(|supply| {
                let path = format!("{supply}/{field}");
                self.number(&path)
                    .filter(|v| range.contains(v))
                    .map(|v| (v, path))
            })
    }

    fn battery_status(&self, current_supply: &str) -> Option<(String, String)> {
        self.battery_supplies
            .iter()
            .filter(|supply| same_battery(current_supply, supply))
            .find_map(|supply| {
                let path = format!("{supply}/status");
                let raw = self.read(&path).ok()?;
                let status = raw.trim();
                matches!(status, "Charging" | "Discharging" | "Full" | "Not charging")
                    .then(|| (status.into(), path))
            })
    }

    fn battery_current(&self) -> Option<CurrentReading> {
        self.battery_supplies.iter().find_map(|supply| {
            let path = format!("{supply}/current_now");
            let raw = self.number(&path).filter(|v| v.abs() <= 100_000_000.0)?;
            let status = self.battery_status(supply);
            (status.is_some() || raw == 0.0).then_some(CurrentReading { raw, path, status })
        })
    }

    pub(super) fn battery_sample(
        &mut self,
        id: &str,
        multiplier: f64,
        readings: &BatteryReadings,
    ) -> Sample {
        let (reading, field, unit, scale, range) = match id {
            "battery_temperature" => (&readings.temperature, "temp", "°C", 10.0, -500.0..=1500.0),
            "battery_voltage" => (
                &readings.voltage,
                "voltage_now",
                "V",
                1_000_000.0,
                VOLTAGE_UV,
            ),
            "battery_level" => (&readings.level, "capacity", "%", 1.0, 0.0..=100.0),
            _ => return self.battery_load(id, multiplier, readings),
        };
        let Some((raw, path)) = reading.get_or_init(|| self.battery_value(field, range, None))
        else {
            return missing(
                id,
                &format!("No readable {field} in power_supply ABI range"),
            );
        };
        let mut s = base(id, unit, path);
        s.value = raw / scale;
        s
    }

    fn auto_current_milliamps(&mut self, current: &CurrentReading) -> bool {
        let magnitude = current.raw.abs();
        let learned = self.battery_current_units.get(&current.path).copied();
        let status = current.status.as_ref().map(|(value, _)| value.as_str());
        // Allow a higher battery current while fast charging.
        let max_milliamps = if status == Some("Charging") {
            30_000.0
        } else {
            12_000.0
        };
        // The kernel ABI uses µA. Keep that unit once the mA interpretation
        // would exceed the current limit, even if later readings become small.
        if magnitude > max_milliamps {
            if learned != Some(false) {
                self.battery_current_units
                    .insert(current.path.clone(), false);
            }
            return false;
        }
        if let Some(milliamps) = learned {
            return milliamps;
        }
        if matches!(status, Some("Charging" | "Discharging")) && magnitude >= 100.0 {
            self.battery_current_units
                .insert(current.path.clone(), true);
            return true;
        }
        false
    }

    fn battery_load(&mut self, id: &str, multiplier: f64, readings: &BatteryReadings) -> Sample {
        let Some(current) = readings.current.get_or_init(|| self.battery_current()) else {
            return missing(
                id,
                "No usable power_supply current_now and battery status pair",
            );
        };
        let CurrentReading { raw, path, status } = current;
        let mut s = base(id, "A", path);
        let milliamps = readings
            .current_milliamps
            .unwrap_or_else(|| self.auto_current_milliamps(current));
        let (scale, unit) = if milliamps {
            (1_000.0, "mA")
        } else {
            (1_000_000.0, "µA")
        };
        s.value = raw / scale;
        match status.as_ref().map(|(value, _)| value.as_str()) {
            Some("Charging") => {
                s.value = s.value.abs();
                s.battery_charging = Some(true);
            }
            Some("Discharging") => {
                s.value = -s.value.abs();
                s.battery_charging = Some(false);
            }
            _ => {} // At full/idle preserve the signed kernel value.
        }
        s.detail = if let Some((status, source)) = status {
            format!(
                "status={status} ({source}), raw current={raw} {unit}, signed current={} A",
                s.value
            )
        } else {
            format!("raw current={raw} {unit}, battery direction unavailable")
        };
        s.detail.push_str(if readings.current_milliamps.is_none() {
            ", unit selection=auto"
        } else {
            ", unit selection=manual"
        });
        if id == "battery_power" {
            let current_supply = supply_path(path);
            let paired_voltage = readings
                .voltage
                .get_or_init(|| self.battery_value("voltage_now", VOLTAGE_UV, None))
                .as_ref()
                .and_then(|voltage| {
                    if same_battery(current_supply, supply_path(&voltage.1)) {
                        Some(voltage.clone())
                    } else {
                        self.battery_value("voltage_now", VOLTAGE_UV, Some(current_supply))
                    }
                });
            let Some((voltage, voltage_path)) = paired_voltage else {
                let mut unavailable = missing(id, "缺少与电流节点配套的可用电压");
                unavailable.source = s.source;
                unavailable.unit = "W".into();
                unavailable.detail.push_str(". ");
                unavailable.detail.push_str(&s.detail);
                return unavailable;
            };
            s.value *= voltage / 1_000_000.0 * multiplier;
            s.unit = "W".into();
            s.source = format!("{path}; {voltage_path}");
            s.detail.push_str(&format!(
                ", raw voltage={voltage} µV, multiplier={multiplier}, power={} W",
                s.value
            ));
        }
        s
    }
}

fn supply_path(field: &str) -> &str {
    field.rsplit_once('/').map_or(field, |(base, _)| base)
}

fn same_battery(first: &str, second: &str) -> bool {
    first == second || matches!((first, second), (BATTERY, BMS) | (BMS, BATTERY))
}

#[cfg(test)]
mod tests {
    use super::*;
    use stari_protocol::wire::Quality;
    use std::fs;
    #[test]
    fn battery_fixed_units_direction_and_missing_differ_from_zero() {
        let root = std::env::temp_dir().join(format!("stari-readers-{}", std::process::id()));
        let dir = root.join("sys/class/power_supply/battery");
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("status"), "Discharging").unwrap();
        fs::write(dir.join("current_now"), "1500000").unwrap();
        fs::write(dir.join("voltage_now"), "4000000").unwrap();
        fs::write(dir.join("temp"), "325").unwrap();
        fs::write(dir.join("capacity"), "64").unwrap();
        let mut c = Collector::at(root.clone());
        let samples = c.sample(
            &[
                "battery_power",
                "battery_temperature",
                "battery_current",
                "battery_voltage",
                "battery_level",
            ]
            .map(String::from),
            "auto",
            2.0,
            Some(false),
            "",
            None,
        );
        assert_eq!(samples[0].value, -12.0);
        assert_eq!(samples[1].value, 32.5);
        assert_eq!(samples[2].value, -1.5);
        assert_eq!(samples[3].value, 4.0);
        assert_eq!(samples[4].value, 64.0);
        assert!(samples[0].detail.contains("raw current=1500000 µA"));
        assert!(
            samples[0]
                .detail
                .contains("raw voltage=4000000 µV, multiplier=2, power=-12 W")
        );
        let load = ["battery_current", "battery_power"].map(String::from);
        fs::write(dir.join("current_now"), "-498").unwrap();
        fs::write(dir.join("voltage_now"), "3883000").unwrap();
        let micro = c.sample(&load, "auto", 1.0, Some(false), "", None);
        let milli = c.sample(&load, "auto", 1.0, Some(true), "", None);
        assert!((milli[0].value - -0.498).abs() < 1e-10);
        assert!((milli[1].value - -1.933734).abs() < 1e-10);
        assert!((micro[1].value * 1_000.0 - milli[1].value).abs() < 1e-10);
        fs::write(dir.join("status"), "Charging").unwrap();
        let charging = c.sample(&load, "auto", 1.0, Some(true), "", None);
        assert_eq!(charging[0].value, -milli[0].value);
        assert_eq!(charging[1].value, -milli[1].value);
        fs::write(dir.join("current_now"), "0").unwrap();
        let zero = c.sample(&load, "auto", 1.0, Some(true), "", None);
        assert!(
            zero.iter()
                .all(|sample| sample.quality == Quality::Valid as i32 && sample.value == 0.0)
        );
        fs::write(dir.join("current_now"), "498").unwrap();
        fs::remove_file(dir.join("voltage_now")).unwrap();
        let missing_voltage = c.sample(&load, "auto", 1.0, None, "", None);
        let power = &missing_voltage[1];
        assert_eq!(power.quality(), Quality::Unavailable);
        assert_eq!(power.source, missing_voltage[0].source);
        assert_eq!(power.unit, "W");
        assert!(power.detail.contains("电压"));
        assert!(power.detail.contains("raw current=498 mA"));
        assert!(power.detail.contains("unit selection=auto"));
        fs::write(dir.join("current_now"), "0").unwrap();
        assert_eq!(
            c.sample(
                &["battery_current".into()],
                "auto",
                1.0,
                Some(false),
                "",
                None
            )[0]
            .quality,
            Quality::Valid as i32
        );
        fs::remove_file(dir.join("current_now")).unwrap();
        assert_eq!(
            c.sample(
                &["battery_current".into()],
                "auto",
                1.0,
                Some(false),
                "",
                None
            )[0]
            .quality,
            Quality::Unavailable as i32
        );
        let s = c.sample(&["fps".into()], "auto", 1.0, Some(false), "", None);
        assert_eq!(s[0].quality, 0);
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn auto_current_uses_node_evidence_and_retains_units_during_idle() {
        let root = std::env::temp_dir().join(format!("stari-auto-current-{}", std::process::id()));
        let dir = root.join("sys/class/power_supply/battery");
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("status"), "Discharging").unwrap();
        fs::write(dir.join("voltage_now"), "4000000").unwrap();
        let load = ["battery_current", "battery_power"].map(String::from);
        let mut c = Collector::at(root.clone());
        for (raw, mode, expected_current) in [
            ("0", None, 0.0),
            ("1750", None, -1.75),
            ("5", None, -0.005),
            ("15000", None, -0.015),
            ("1750000", None, -1.75),
            ("1750", None, -0.00175),
            ("1750", Some(true), -1.75),
            ("0", None, 0.0),
            ("1750", None, -0.00175),
        ] {
            fs::write(dir.join("current_now"), raw).unwrap();
            let samples = c.sample(&load, "auto", 1.0, mode, "", None);
            assert_eq!(
                samples[0].value, expected_current,
                "raw={raw}, mode={mode:?}"
            );
            assert_eq!(samples[1].value, expected_current * 4.0);
            assert_eq!(
                samples[0].detail.contains("unit selection=auto"),
                mode.is_none()
            );
        }
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn discovers_internal_batteries_and_keeps_power_with_its_current_sensor() {
        let root =
            std::env::temp_dir().join(format!("stari-battery-supplies-{}", std::process::id()));
        let supplies = root.join("sys/class/power_supply");
        for (name, attrs) in [
            (
                "accessory",
                &[("type", "Battery"), ("scope", "Device"), ("temp", "990")][..],
            ),
            (
                "aux-gauge",
                &[("type", "Battery"), ("current_now", "900000")][..],
            ),
            (
                "battery",
                &[("voltage_now", "4200000"), ("current_now", "-2147483648")][..],
            ),
            (
                "vendor-main",
                &[
                    ("type", "Battery"),
                    ("status", "Charging"),
                    ("temp", "305"),
                    ("current_now", "-1000000"),
                    ("voltage_now", "3800000"),
                ][..],
            ),
        ] {
            let dir = supplies.join(name);
            fs::create_dir_all(&dir).unwrap();
            for (key, value) in attrs {
                fs::write(dir.join(key), value).unwrap();
            }
        }
        let mut collector = Collector::at(root.clone());
        let batch = BatteryReadings::default();
        assert_eq!(
            collector
                .battery_sample("battery_temperature", 1.0, &batch)
                .value,
            30.5
        );
        assert_eq!(
            collector
                .battery_sample("battery_voltage", 1.0, &batch)
                .value,
            4.2
        );
        let power = collector.battery_sample("battery_power", 1.0, &batch);
        assert_eq!(power.value, 3.8);
        assert!(power.source.ends_with("vendor-main/voltage_now"));
        assert!(power.detail.contains("vendor-main/status"));
        fs::remove_file(supplies.join("vendor-main/voltage_now")).unwrap();
        assert_eq!(
            collector
                .battery_sample("battery_power", 1.0, &BatteryReadings::default())
                .quality,
            Quality::Unavailable as i32
        );
        fs::create_dir_all(supplies.join("bms")).unwrap();
        fs::write(supplies.join("bms/current_now"), "1000000").unwrap();
        fs::write(supplies.join("battery/status"), "Discharging").unwrap();
        let canonical = collector.battery_sample("battery_power", 1.0, &BatteryReadings::default());
        assert_eq!(canonical.value, -4.2);
        assert!(canonical.source.contains("bms/current_now"));
        fs::remove_dir_all(root).unwrap();
    }
}
