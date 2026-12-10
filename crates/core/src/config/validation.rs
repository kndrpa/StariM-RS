use super::{CONFIG_SCHEMA_VERSION, IDS};
use stari_protocol::wire::{
    Configuration, DisplayProfile, Item, MonitorBackplate, PanelMode, PowerDirection, Row,
    ValueColorRule,
};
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
    for panel in [
        &c.portrait_notifications,
        &c.portrait_controls,
        &c.landscape_notifications,
        &c.landscape_controls,
    ]
    .into_iter()
    .flatten()
    {
        let mode = PanelMode::try_from(panel.mode).map_err(|_| "Unknown panel display mode")?;
        if mode == PanelMode::Independent && panel.profile.is_none() {
            return Err("Missing independent panel layout".into());
        }
        if let Some(profile) = &panel.profile {
            validate_display_profile(profile)?;
        }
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
        if let Some(icon) = &item.label_icon
            && ((icon.size_dp != 0 && !(4..=40).contains(&icon.size_dp))
                || !valid_icon_pixels(&icon.custom_argb))
        {
            return Err(format!("Invalid label icon for {}", item.id));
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
        if item.label_separator > 2
            || item.text_weight > 2
            || item.frequency_unit > 2
            || (!matches!(item.id.as_str(), "cpu" | "gpu") && item.frequency_unit != 0)
            || (item.id != "cpu" && item.frequency_use_tilde)
        {
            return Err(format!("Invalid text format for {}", item.id));
        }
        validate_value_colors(item)?;
    }
    Ok(())
}

fn valid_icon_pixels(encoded: &str) -> bool {
    // 4096 bytes produce 5462 Base64 characters and two padding characters.
    encoded.is_empty()
        || (encoded.len() == 5464
            && encoded
                .split_at_checked(5462)
                .is_some_and(|(pixels, padding)| {
                    padding == "=="
                        && pixels.bytes().all(|byte| {
                            byte.is_ascii_alphanumeric() || byte == b'-' || byte == b'_'
                        })
                }))
}

fn validate_value_colors(item: &Item) -> Result<(), String> {
    let rules = &item.value_color_rules;
    let supported = matches!(
        item.id.as_str(),
        "cpu_temperature"
            | "battery_temperature"
            | "battery_power"
            | "battery_level"
            | "fps"
            | "cpu"
            | "gpu"
            | "battery_current"
    );
    if (!supported && (item.value_colors_enabled || item.color_label || !rules.is_empty()))
        || rules.len() > 12
    {
        return Err(format!("Invalid value colors for {}", item.id));
    }
    let any = PowerDirection::AnyDirection as i32;
    for (index, rule) in rules.iter().enumerate() {
        let invalid = rule.minimum.is_none() && rule.maximum.is_none()
            || [rule.minimum, rule.maximum]
                .into_iter()
                .flatten()
                .any(|limit| !limit.is_finite())
            || rule.minimum.zip(rule.maximum).is_some_and(|(low, high)| {
                low > high || (low == high && (rule.exclude_minimum || rule.exclude_maximum))
            })
            || PowerDirection::try_from(rule.direction).is_err()
            || (item.id != "battery_power" && rule.direction != any);
        if invalid {
            return Err(format!("Invalid value color range for {}", item.id));
        }
        if rules[..index].iter().any(|prior| {
            (rule.direction == any || prior.direction == any || rule.direction == prior.direction)
                && !range_before(rule, prior)
                && !range_before(prior, rule)
        }) {
            return Err(format!("Overlapping value color ranges for {}", item.id));
        }
    }
    Ok(())
}

fn range_before(left: &ValueColorRule, right: &ValueColorRule) -> bool {
    left.maximum.zip(right.minimum).is_some_and(|(high, low)| {
        high < low || (high == low && (left.exclude_maximum || right.exclude_minimum))
    })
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
        && row.alignment <= 2
}

fn valid_backplate(plate: &MonitorBackplate) -> bool {
    plate.width_dp <= 2000
        && plate.height_dp <= 500
        && plate.horizontal_padding_dp <= 80
        && plate.vertical_padding_dp <= 80
        && plate.corner_radius_dp <= 250
}

pub fn validate_display_profile(profile: &DisplayProfile) -> Result<(), String> {
    if !profile.backplate.as_ref().is_none_or(valid_backplate)
        || profile
            .items
            .iter()
            .any(|item| !item.free_backplate.as_ref().is_none_or(valid_backplate))
    {
        return Err("Invalid monitor backplate size".into());
    }
    if profile
        .text_shadow_strength
        .is_some_and(|strength| strength > 500)
    {
        return Err("Invalid text shadow strength".into());
    }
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
        if item.hide_frequency_parentheses && !matches!(item.id.as_str(), "cpu" | "gpu") {
            return Err("Unexpected frequency parentheses option".into());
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
            || item.free_x_dp.unsigned_abs() > 1000
            || item.free_y_dp.unsigned_abs() > 1000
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
