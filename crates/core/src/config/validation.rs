use super::{CONFIG_SCHEMA_VERSION, IDS};
use stari_protocol::wire::{Configuration, DisplayProfile, Row};
use std::collections::BTreeSet;

pub fn validate_config(c: &Configuration) -> Result<(), String> {
    if c.schema_version != CONFIG_SCHEMA_VERSION {
        return Err("Unsupported configuration schema".into());
    }
    if !matches!(c.display_mode.as_str(), "overlay" | "status_bar") {
        return Err("Unknown display mode".into());
    }
    if !matches!(c.gpu_profile.as_str(), "auto" | "mtk" | "qualcomm") {
        return Err("Unknown GPU profile".into());
    }
    if !matches!(
        c.fps_source.as_str(),
        "" | "task" | "panel" | "timestats" | "fpsgo"
    ) {
        return Err("Unknown FPS source".into());
    }
    if !(0.1..=4.0).contains(&c.power_multiplier) {
        return Err("Power multiplier must be 0.1–4".into());
    }
    if !c.clock_pattern.is_empty() && !valid_clock_pattern(&c.clock_pattern) {
        return Err("Invalid clock pattern".into());
    }
    for profile in [&c.portrait_profile, &c.landscape_profile] {
        validate_display_profile(profile.as_ref().ok_or("Missing orientation layout")?)?;
    }
    if c.items.len() != IDS.len() {
        return Err("Configuration must contain every supported item exactly once".into());
    }
    let mut ids = BTreeSet::new();
    for item in &c.items {
        if !IDS.contains(&item.id.as_str()) || !ids.insert(&item.id) {
            return Err(format!("Unknown or duplicate item: {}", item.id));
        }
        if item.label.chars().count() > 24 || item.label.chars().any(char::is_control) {
            return Err("Labels may contain at most 24 printable characters".into());
        }
        if !(5.0..=32.0).contains(&item.label_sp) || !(5.0..=32.0).contains(&item.value_sp) {
            return Err(format!("Invalid font size: {}", item.id));
        }
        if !(250..=60_000).contains(&item.interval_ms) {
            return Err("Sampling interval must be 250–60000ms".into());
        }
        if item.decimals > 5 && !(item.id == "fps" && item.decimals == 6) {
            return Err("Unknown decimal format".into());
        }
        let valid_unit = match item.id.as_str() {
            "battery_voltage" => matches!(item.unit.as_str(), "V" | "mV"),
            "battery_current" => matches!(item.unit.as_str(), "A" | "mA"),
            "battery_power" => item.unit == "W",
            "battery_temperature" | "cpu_temperature" => matches!(item.unit.as_str(), "°C" | "C"),
            "cpu" | "gpu" | "ram" | "swap" | "battery_level" => item.unit == "%",
            "fps" => item.unit == "fps",
            "network" => matches!(item.unit.as_str(), "auto" | "B/s" | "KB/s" | "MB/s"),
            "time" | "date" => item.unit.is_empty(),
            _ => false,
        };
        if !valid_unit {
            return Err(format!("Unsupported unit for {}", item.id));
        }
        if item.unit_suffix.as_deref().is_some_and(|suffix| {
            matches!(item.id.as_str(), "time" | "date") || !valid_suffix(suffix)
        }) || item.frequency_unit_suffix.as_deref().is_some_and(|suffix| {
            !matches!(item.id.as_str(), "cpu" | "gpu") || !valid_suffix(suffix)
        }) {
            return Err(format!("Invalid unit suffix for {}", item.id));
        }
    }
    Ok(())
}

fn valid_clock_pattern(pattern: &str) -> bool {
    pattern.chars().count() <= 32
        && pattern.chars().any(|ch| "HhKkms".contains(ch))
        && pattern
            .chars()
            .all(|ch| "HhKkmsa :.-/时分秒時".contains(ch))
}

fn valid_suffix(suffix: &str) -> bool {
    suffix.chars().count() <= 12 && !suffix.chars().any(char::is_control)
}

fn valid_row(row: &Row) -> bool {
    row.offset_x_dp.unsigned_abs() <= 1000
        && (-20.0..=100.0).contains(&row.item_spacing_dp)
        && (1..=IDS.len() as u32).contains(&row.items_per_row)
}

pub fn validate_display_profile(profile: &DisplayProfile) -> Result<(), String> {
    if profile.offset_x_dp.unsigned_abs() > 1000
        || profile.offset_y_dp.unsigned_abs() > 1000
        || !(-20.0..=100.0).contains(&profile.row_spacing_dp)
        || profile.safe_left_dp > 80
        || profile.safe_right_dp > 80
        || profile.rows.len() > IDS.len()
    {
        return Err("Invalid orientation layout".into());
    }
    if [
        profile.scale_percent,
        profile.text_scale_percent,
        profile.graphics_scale_percent,
        profile.spacing_scale_percent,
    ]
    .into_iter()
    .any(|scale| scale != 0 && !(50..=200).contains(&scale))
    {
        return Err("Scale must be 50–200%".into());
    }
    if !profile.rows.iter().all(valid_row) {
        return Err("Invalid orientation row layout".into());
    }
    if profile.items.len() != IDS.len() {
        return Err("Orientation layout must contain every item exactly once".into());
    }
    let mut ids = BTreeSet::new();
    let mut orders = BTreeSet::new();
    for item in &profile.items {
        if !IDS.contains(&item.id.as_str()) || !ids.insert(&item.id) {
            return Err(format!(
                "Unknown or duplicate orientation item: {}",
                item.id
            ));
        }
        if item.order >= IDS.len() as u32 || !orders.insert(item.order) {
            return Err("Orientation item order must be consecutive and unique".into());
        }
        if item.cpu_frequency_mode > 2 || (item.id != "cpu" && item.cpu_frequency_mode != 0) {
            return Err("Invalid CPU frequency mode".into());
        }
        if !item.charging_replaces.is_empty()
            && (!item.charging_only
                || item.charging_replaces == item.id
                || !IDS.contains(&item.charging_replaces.as_str()))
        {
            return Err(format!("Invalid charging replacement: {}", item.id));
        }
        if item.offset_x_dp.unsigned_abs() > 1000
            || item.offset_y_dp.unsigned_abs() > 1000
            || !(-20.0..=100.0).contains(&item.bar_usage_gap_dp)
            || !(-20.0..=100.0).contains(&item.usage_frequency_gap_dp)
        {
            return Err(format!(
                "Invalid orientation offset or spacing: {}",
                item.id
            ));
        }
    }
    Ok(())
}
