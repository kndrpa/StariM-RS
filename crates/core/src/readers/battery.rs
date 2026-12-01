use super::{Collector, base, missing};
use stari_protocol::wire::Sample;
use std::{cell::OnceCell, ops::RangeInclusive};

const POWER_SUPPLY: &str = "/sys/class/power_supply";
const BATTERY: &str = "/sys/class/power_supply/battery";
const BMS: &str = "/sys/class/power_supply/bms";
const VOLTAGE_UV: RangeInclusive<f64> = 0.0..=20_000_000.0;

#[derive(Default)]
pub(super) struct BatteryReadings {
    temperature: OnceCell<Option<(f64, String)>>,
    voltage: OnceCell<Option<(f64, String)>>,
    current: OnceCell<Option<CurrentReading>>,
}

struct CurrentReading {
    raw: f64,
    path: String,
    status: Option<(String, String)>,
}

impl Collector {
    pub(super) fn discover_batteries(&mut self) {
        let device_scoped = |base: &str| {
            self.read(&format!("{base}/scope"))
                .is_ok_and(|v| v.trim() == "Device")
        };
        let mut internal: Vec<_> = self
            .entries(POWER_SUPPLY)
            .into_iter()
            .filter_map(|entry| {
                let name = entry.file_name();
                let name = name.to_str()?;
                if matches!(name, "battery" | "bms") {
                    return None;
                }
                let base = format!("{POWER_SUPPLY}/{name}");
                (self
                    .read(&format!("{base}/type"))
                    .is_ok_and(|v| v.trim() == "Battery")
                    && !device_scoped(&base))
                .then_some(base)
            })
            .collect();
        internal.sort_unstable();
        let canonical = [BATTERY, BMS].map(|base| (!device_scoped(base)).then_some(base));
        self.battery_supplies
            .extend(canonical.into_iter().flatten().map(String::from));
        self.battery_supplies.extend(internal);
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
        &self,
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

    fn battery_load(&self, id: &str, multiplier: f64, readings: &BatteryReadings) -> Sample {
        let Some(CurrentReading { raw, path, status }) =
            readings.current.get_or_init(|| self.battery_current())
        else {
            return missing(
                id,
                "No usable power_supply current_now and battery status pair",
            );
        };
        let mut s = base(id, "A", path);
        s.value = raw / 1_000_000.0;
        match status.as_ref().map(|(value, _)| value.as_str()) {
            Some("Charging") => s.value = s.value.abs(),
            Some("Discharging") => s.value = -s.value.abs(),
            _ => {} // At full/idle preserve the signed kernel value.
        }
        s.detail = if let Some((status, source)) = status {
            format!(
                "status={status} ({source}), raw current={raw} µA, signed current={} A",
                s.value
            )
        } else {
            "Current is zero, battery direction unavailable".into()
        };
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
                return missing(id, "No usable voltage for the battery reporting current");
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
        let mut c = Collector::at(root.clone());
        let samples = c.sample(
            &[
                "battery_power",
                "battery_temperature",
                "battery_current",
                "battery_voltage",
            ]
            .map(String::from),
            "auto",
            2.0,
            "",
            None,
        );
        assert_eq!(samples[0].value, -12.0);
        assert_eq!(samples[1].value, 32.5);
        assert_eq!(samples[2].value, -1.5);
        assert_eq!(samples[3].value, 4.0);
        assert!(samples[0].detail.contains("raw current=1500000 µA"));
        assert!(
            samples[0]
                .detail
                .contains("raw voltage=4000000 µV, multiplier=2, power=-12 W")
        );
        fs::write(dir.join("current_now"), "0").unwrap();
        assert_eq!(
            c.sample(&["battery_current".into()], "auto", 1.0, "", None)[0].quality,
            Quality::Valid as i32
        );
        fs::remove_file(dir.join("current_now")).unwrap();
        assert_eq!(
            c.sample(&["battery_current".into()], "auto", 1.0, "", None)[0].quality,
            Quality::Unavailable as i32
        );
        let s = c.sample(&["fps".into()], "auto", 1.0, "", None);
        assert_eq!(s[0].quality, 0);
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
        let collector = Collector::at(root.clone());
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
