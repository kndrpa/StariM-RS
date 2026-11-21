use serde::{Deserialize, Serialize};
use stari_protocol::wire::{Configuration, DisplayProfile, Item, ItemLayout, Row};
use std::collections::BTreeSet;

const IDS: &[&str] = &[
    "cpu",
    "gpu",
    "ram",
    "swap",
    "battery_temperature",
    "battery_power",
    "battery_voltage",
    "battery_current",
    "fps",
    "cpu_temperature",
    "network",
    "time",
    "date",
];
const MAX_BACKUP_BYTES: usize = 128 * 1024;

fn combine_offset(base: i32, positive: u32, negative: u32) -> i32 {
    (i64::from(base) + i64::from(positive) - i64::from(negative))
        .clamp(i64::from(i32::MIN), i64::from(i32::MAX)) as i32
}

pub fn metric_ids() -> &'static [&'static str] {
    IDS
}

pub fn default_config() -> Configuration {
    // Defaults from the StariMonitor Next settings backup.
    let labels = [
        "CPU", "GPU", "内存", "Z", "温度", "功耗", "电压", "电流", "FPS", "Tc", "N", " .", " ",
    ];
    let units = [
        "%", "%", "%", "%", "°C", "W", "V", "A", "fps", "°C", "auto", "", "",
    ];
    let mut config = Configuration {
        schema_version: 1,
        enabled: true,
        display_mode: "overlay".into(),
        show_portrait: true,
        show_landscape: true,
        show_screen_off: false,
        auto_tint: true,
        text_color: 0xffff_ffff,
        bold: true,
        items_per_row: 7,
        offset_x_dp: 0,
        offset_y_dp: -2,
        row_spacing_dp: 0.0,
        rows: (0..IDS.len())
            .map(|index| Row {
                offset_x_dp: if index == 0 { 4 } else { 0 },
                item_spacing_dp: -6.0,
                items_per_row: None,
            })
            .collect(),
        items: IDS
            .iter()
            .enumerate()
            .map(|(i, id)| Item {
                id: (*id).into(),
                label: labels[i].into(),
                enabled: matches!(
                    *id,
                    "cpu"
                        | "gpu"
                        | "ram"
                        | "battery_temperature"
                        | "battery_power"
                        | "fps"
                        | "time"
                        | "battery_voltage"
                ),
                order: i as u32,
                label_sp: 7.0,
                value_sp: if *id == "swap" { 9.0 } else { 7.0 },
                interval_ms: 1000,
                landscape_only: false,
                decimals: match *id {
                    "battery_temperature" | "cpu_temperature" => 1,
                    "battery_power" => 3,
                    "battery_current" => 4,
                    "battery_voltage" => 5,
                    "fps" => 6,
                    _ => 0,
                },
                unit: units[i].into(),
                show_bar: matches!(*id, "cpu" | "gpu"),
                show_usage: true,
                show_frequency: true,
            })
            .collect(),
        gpu_profile: "auto".into(),
        power_multiplier: 2.0,
        clock_seconds: true,
        clock_24h: true,
        date_year: true,
        date_month: true,
        date_day: true,
        home_enabled: true,
        cpu_bar_colored: true,
        gpu_bar_colored: true,
        portrait_profile: None,
        landscape_profile: None,
    };
    let legacy_order = [0, 1, 2, 3, 4, 6, 9, 10, 5, 11, 12, 7, 8];
    for (index, item) in config.items.iter_mut().enumerate() {
        item.order = legacy_order[index];
    }
    let mut landscape = profile_from_flat(&config);
    landscape.legacy_spacing = true;
    for item in &mut landscape.items {
        item.show_frequency_unit = false;
    }
    let mut portrait = landscape.clone();
    landscape.items_per_row = 8;
    portrait.offset_x_dp = -1;
    portrait.rows[0].items_per_row = Some(13);
    for item in &mut portrait.items {
        match item.id.as_str() {
            "time" | "battery_voltage" => item.enabled = false,
            "cpu" => item.bar_usage_gap_dp = 1.5,
            _ => {}
        }
    }
    config.portrait_profile = Some(portrait);
    config.landscape_profile = Some(landscape);
    config
}

fn profile_from_flat(config: &Configuration) -> DisplayProfile {
    DisplayProfile {
        items_per_row: config.items_per_row,
        offset_x_dp: config.offset_x_dp,
        offset_y_dp: config.offset_y_dp,
        row_spacing_dp: config.row_spacing_dp,
        rows: config.rows.clone(),
        legacy_spacing: false,
        safe_left_dp: 0,
        safe_right_dp: 0,
        items: config
            .items
            .iter()
            .map(|item| ItemLayout {
                id: item.id.clone(),
                enabled: item.enabled,
                order: item.order,
                offset_x_dp: 0,
                offset_y_dp: 0,
                show_bar: item.show_bar,
                show_usage: item.show_usage,
                show_frequency: item.show_frequency,
                show_frequency_unit: true,
                bar_usage_gap_dp: 2.0,
                usage_frequency_gap_dp: 0.0,
                offset_left_dp: 0,
                offset_right_dp: 0,
                offset_up_dp: 0,
                offset_down_dp: 0,
                charging_only: false,
                charging_replaces: String::new(),
            })
            .collect(),
    }
}

pub fn migrate_landscape_only(c: &mut Configuration) {
    if !c.items.iter().any(|item| item.landscape_only) {
        return;
    }
    if c.portrait_profile.is_none() {
        c.portrait_profile = Some(profile_from_flat(c));
    }
    let portrait = c.portrait_profile.as_mut().unwrap();
    for item in &mut c.items {
        if item.landscape_only {
            if let Some(layout) = portrait
                .items
                .iter_mut()
                .find(|layout| layout.id == item.id)
            {
                layout.enabled = false;
            }
            item.landscape_only = false;
        }
    }
}

pub fn validate_config(c: &Configuration) -> Result<(), String> {
    if c.schema_version != 1 {
        return Err("Unsupported configuration schema".into());
    }
    if !matches!(c.display_mode.as_str(), "overlay" | "status_bar") {
        return Err("Unknown display mode".into());
    }
    if !matches!(c.gpu_profile.as_str(), "auto" | "mtk" | "qualcomm") {
        return Err("Unknown GPU profile".into());
    }
    if !(1..=13).contains(&c.items_per_row) {
        return Err("Items per row must be 1–13".into());
    }
    if c.offset_x_dp.unsigned_abs() > 1000 || c.offset_y_dp.unsigned_abs() > 1000 {
        return Err("Offset is outside ±1000dp".into());
    }
    if !c.row_spacing_dp.is_finite() || !(-20.0..=100.0).contains(&c.row_spacing_dp) {
        return Err("Invalid row spacing".into());
    }
    if !(0.1..=4.0).contains(&c.power_multiplier) {
        return Err("Power multiplier must be 0.1–4".into());
    }
    if c.rows.len() > IDS.len() {
        return Err("Too many row configurations".into());
    }
    for row in &c.rows {
        if !valid_row(row) {
            return Err("Invalid row offset, spacing or item limit".into());
        }
    }
    if let Some(profile) = &c.portrait_profile {
        validate_profile(profile)?;
    }
    if let Some(profile) = &c.landscape_profile {
        validate_profile(profile)?;
    }
    if c.items.len() != IDS.len() {
        return Err("Configuration must contain every supported item exactly once".into());
    }
    let mut ids = BTreeSet::new();
    let mut orders = BTreeSet::new();
    for item in &c.items {
        if !IDS.contains(&item.id.as_str()) || !ids.insert(&item.id) {
            return Err(format!("Unknown or duplicate item: {}", item.id));
        }
        if item.order >= IDS.len() as u32 || !orders.insert(item.order) {
            return Err("Item order must be a permutation of 0–12".into());
        }
        if item.label.chars().count() > 24 || item.label.chars().any(char::is_control) {
            return Err("Labels may contain at most 24 printable characters".into());
        }
        if !item.label_sp.is_finite()
            || !item.value_sp.is_finite()
            || !(5.0..=32.0).contains(&item.label_sp)
            || !(5.0..=32.0).contains(&item.value_sp)
        {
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
            "cpu" | "gpu" | "ram" | "swap" => item.unit == "%",
            "fps" => item.unit == "fps",
            "network" => matches!(item.unit.as_str(), "auto" | "B/s" | "KB/s" | "MB/s"),
            "time" | "date" => item.unit.is_empty(),
            _ => false,
        };
        if !valid_unit {
            return Err(format!("Unsupported unit for {}", item.id));
        }
    }
    Ok(())
}

fn valid_row(row: &Row) -> bool {
    row.offset_x_dp.unsigned_abs() <= 1000
        && (-20.0..=100.0).contains(&row.item_spacing_dp)
        && row
            .items_per_row
            .is_none_or(|limit| (1..=13).contains(&limit))
}

fn validate_profile(profile: &DisplayProfile) -> Result<(), String> {
    if !(1..=13).contains(&profile.items_per_row)
        || profile.offset_x_dp.unsigned_abs() > 1000
        || profile.offset_y_dp.unsigned_abs() > 1000
        || !profile.row_spacing_dp.is_finite()
        || !(-20.0..=100.0).contains(&profile.row_spacing_dp)
        || profile.safe_left_dp > 80
        || profile.safe_right_dp > 80
        || profile.rows.len() > IDS.len()
    {
        return Err("Invalid orientation layout".into());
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
            return Err("Orientation item order must be a permutation of 0–12".into());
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
            || item.offset_left_dp > 1000
            || item.offset_right_dp > 1000
            || item.offset_up_dp > 1000
            || item.offset_down_dp > 1000
            || combine_offset(item.offset_x_dp, item.offset_right_dp, item.offset_left_dp)
                .unsigned_abs()
                > 1000
            || combine_offset(item.offset_y_dp, item.offset_down_dp, item.offset_up_dp)
                .unsigned_abs()
                > 1000
            || !item.bar_usage_gap_dp.is_finite()
            || !(-20.0..=100.0).contains(&item.bar_usage_gap_dp)
            || !item.usage_frequency_gap_dp.is_finite()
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

// Explicit DTOs preserve field types. JSON numeric representation never decides
// whether a setting is an int or a float, and telemetry cannot enter a backup.
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Backup {
    format: String,
    schema_version: u32,
    config: ConfigDto,
}

macro_rules! mirror {
    ($dto:ident, $wire:ty, { $($(#[$attr:meta])* $field:ident: $type:ty),* $(,)? }) => {
        #[derive(Serialize, Deserialize)]
        #[serde(deny_unknown_fields)]
        struct $dto { $( $(#[$attr])* $field: $type, )* }
        impl From<&$wire> for $dto {
            fn from(value: &$wire) -> Self { Self { $( $field: value.$field.clone().into(), )* } }
        }
        impl From<$dto> for $wire {
            fn from(value: $dto) -> Self { Self { $( $field: value.$field.into(), )* } }
        }
    }
}
mirror!(RowDto, Row, {
    offset_x_dp: i32,
    item_spacing_dp: f32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    items_per_row: Option<u32>,
});
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct ItemLayoutDto {
    id: String,
    enabled: bool,
    order: u32,
    offset_x_dp: i32,
    offset_y_dp: i32,
    show_bar: bool,
    show_usage: bool,
    show_frequency: bool,
    show_frequency_unit: bool,
    bar_usage_gap_dp: f32,
    usage_frequency_gap_dp: f32,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    charging_only: bool,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    charging_replaces: String,
    #[serde(default)]
    #[serde(skip_serializing)]
    offset_left_dp: u32,
    #[serde(default)]
    #[serde(skip_serializing)]
    offset_right_dp: u32,
    #[serde(default)]
    #[serde(skip_serializing)]
    offset_up_dp: u32,
    #[serde(default)]
    #[serde(skip_serializing)]
    offset_down_dp: u32,
}
impl From<&ItemLayout> for ItemLayoutDto {
    fn from(value: &ItemLayout) -> Self {
        Self {
            id: value.id.clone(),
            enabled: value.enabled,
            order: value.order,
            offset_x_dp: combine_offset(
                value.offset_x_dp,
                value.offset_right_dp,
                value.offset_left_dp,
            ),
            offset_y_dp: combine_offset(
                value.offset_y_dp,
                value.offset_down_dp,
                value.offset_up_dp,
            ),
            show_bar: value.show_bar,
            show_usage: value.show_usage,
            show_frequency: value.show_frequency,
            show_frequency_unit: value.show_frequency_unit,
            bar_usage_gap_dp: value.bar_usage_gap_dp,
            usage_frequency_gap_dp: value.usage_frequency_gap_dp,
            charging_only: value.charging_only,
            charging_replaces: value.charging_replaces.clone(),
            offset_left_dp: 0,
            offset_right_dp: 0,
            offset_up_dp: 0,
            offset_down_dp: 0,
        }
    }
}
impl From<ItemLayoutDto> for ItemLayout {
    fn from(value: ItemLayoutDto) -> Self {
        Self {
            id: value.id,
            enabled: value.enabled,
            order: value.order,
            offset_x_dp: combine_offset(
                value.offset_x_dp,
                value.offset_right_dp,
                value.offset_left_dp,
            ),
            offset_y_dp: combine_offset(
                value.offset_y_dp,
                value.offset_down_dp,
                value.offset_up_dp,
            ),
            show_bar: value.show_bar,
            show_usage: value.show_usage,
            show_frequency: value.show_frequency,
            show_frequency_unit: value.show_frequency_unit,
            bar_usage_gap_dp: value.bar_usage_gap_dp,
            usage_frequency_gap_dp: value.usage_frequency_gap_dp,
            charging_only: value.charging_only,
            charging_replaces: value.charging_replaces,
            offset_left_dp: 0,
            offset_right_dp: 0,
            offset_up_dp: 0,
            offset_down_dp: 0,
        }
    }
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct DisplayProfileDto {
    items_per_row: u32,
    offset_x_dp: i32,
    offset_y_dp: i32,
    row_spacing_dp: f32,
    rows: Vec<RowDto>,
    items: Vec<ItemLayoutDto>,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    legacy_spacing: bool,
    #[serde(default)]
    safe_left_dp: u32,
    #[serde(default)]
    safe_right_dp: u32,
}
impl From<&DisplayProfile> for DisplayProfileDto {
    fn from(value: &DisplayProfile) -> Self {
        Self {
            items_per_row: value.items_per_row,
            offset_x_dp: value.offset_x_dp,
            offset_y_dp: value.offset_y_dp,
            row_spacing_dp: value.row_spacing_dp,
            rows: value.rows.iter().map(RowDto::from).collect(),
            items: value.items.iter().map(ItemLayoutDto::from).collect(),
            legacy_spacing: value.legacy_spacing,
            safe_left_dp: value.safe_left_dp,
            safe_right_dp: value.safe_right_dp,
        }
    }
}
impl From<DisplayProfileDto> for DisplayProfile {
    fn from(value: DisplayProfileDto) -> Self {
        Self {
            items_per_row: value.items_per_row,
            offset_x_dp: value.offset_x_dp,
            offset_y_dp: value.offset_y_dp,
            row_spacing_dp: value.row_spacing_dp,
            rows: value.rows.into_iter().map(Into::into).collect(),
            items: value.items.into_iter().map(Into::into).collect(),
            legacy_spacing: value.legacy_spacing,
            safe_left_dp: value.safe_left_dp,
            safe_right_dp: value.safe_right_dp,
        }
    }
}
mirror!(ItemDto, Item, {
    id: String, label: String, enabled: bool, order: u32,
    label_sp: f32, value_sp: f32, interval_ms: u32, landscape_only: bool,
    decimals: u32, unit: String, show_bar: bool, show_usage: bool, show_frequency: bool,
});
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct ConfigDto {
    schema_version: u32,
    enabled: bool,
    display_mode: String,
    show_portrait: bool,
    show_landscape: bool,
    show_screen_off: bool,
    auto_tint: bool,
    text_color: u32,
    bold: bool,
    items_per_row: u32,
    offset_x_dp: i32,
    offset_y_dp: i32,
    row_spacing_dp: f32,
    rows: Vec<RowDto>,
    items: Vec<ItemDto>,
    gpu_profile: String,
    power_multiplier: f64,
    clock_seconds: bool,
    clock_24h: bool,
    date_year: bool,
    date_month: bool,
    date_day: bool,
    home_enabled: bool,
    #[serde(default, skip_serializing, rename = "allow_systemui_restart")]
    _legacy_allow_systemui_restart: bool,
    #[serde(default = "default_cpu_bar_colored")]
    cpu_bar_colored: bool,
    #[serde(default)]
    gpu_bar_colored: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    portrait_profile: Option<DisplayProfileDto>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    landscape_profile: Option<DisplayProfileDto>,
}
impl From<&Configuration> for ConfigDto {
    fn from(c: &Configuration) -> Self {
        Self {
            schema_version: c.schema_version,
            enabled: c.enabled,
            display_mode: c.display_mode.clone(),
            show_portrait: c.show_portrait,
            show_landscape: c.show_landscape,
            show_screen_off: c.show_screen_off,
            auto_tint: c.auto_tint,
            text_color: c.text_color,
            bold: c.bold,
            items_per_row: c.items_per_row,
            offset_x_dp: c.offset_x_dp,
            offset_y_dp: c.offset_y_dp,
            row_spacing_dp: c.row_spacing_dp,
            rows: c.rows.iter().map(RowDto::from).collect(),
            items: c.items.iter().map(ItemDto::from).collect(),
            gpu_profile: c.gpu_profile.clone(),
            power_multiplier: c.power_multiplier,
            clock_seconds: c.clock_seconds,
            clock_24h: c.clock_24h,
            date_year: c.date_year,
            date_month: c.date_month,
            date_day: c.date_day,
            home_enabled: c.home_enabled,
            _legacy_allow_systemui_restart: false,
            cpu_bar_colored: c.cpu_bar_colored,
            gpu_bar_colored: c.gpu_bar_colored,
            portrait_profile: c.portrait_profile.as_ref().map(DisplayProfileDto::from),
            landscape_profile: c.landscape_profile.as_ref().map(DisplayProfileDto::from),
        }
    }
}
impl From<ConfigDto> for Configuration {
    fn from(c: ConfigDto) -> Self {
        Self {
            schema_version: c.schema_version,
            enabled: c.enabled,
            display_mode: c.display_mode,
            show_portrait: c.show_portrait,
            show_landscape: c.show_landscape,
            show_screen_off: c.show_screen_off,
            auto_tint: c.auto_tint,
            text_color: c.text_color,
            bold: c.bold,
            items_per_row: c.items_per_row,
            offset_x_dp: c.offset_x_dp,
            offset_y_dp: c.offset_y_dp,
            row_spacing_dp: c.row_spacing_dp,
            rows: c.rows.into_iter().map(Into::into).collect(),
            items: c.items.into_iter().map(Into::into).collect(),
            gpu_profile: c.gpu_profile,
            power_multiplier: c.power_multiplier,
            clock_seconds: c.clock_seconds,
            clock_24h: c.clock_24h,
            date_year: c.date_year,
            date_month: c.date_month,
            date_day: c.date_day,
            home_enabled: c.home_enabled,
            cpu_bar_colored: c.cpu_bar_colored,
            gpu_bar_colored: c.gpu_bar_colored,
            portrait_profile: c.portrait_profile.map(Into::into),
            landscape_profile: c.landscape_profile.map(Into::into),
        }
    }
}

fn default_cpu_bar_colored() -> bool {
    true
}

pub fn export_config(c: &Configuration) -> Result<String, String> {
    validate_config(c)?;
    serde_json::to_string_pretty(&Backup {
        format: "stari-monitor-next".into(),
        schema_version: 1,
        config: c.into(),
    })
    .map_err(|e| e.to_string())
}
pub fn import_config(json: &str) -> Result<Configuration, String> {
    if json.len() > MAX_BACKUP_BYTES {
        return Err("Configuration backup exceeds 128 KiB".into());
    }
    let backup: Backup = serde_json::from_str(json).map_err(|e| format!("Invalid backup: {e}"))?;
    if backup.format != "stari-monitor-next" || backup.schema_version != 1 {
        return Err("Unsupported backup format or schema".into());
    }
    let mut c = backup.config.into();
    validate_config(&c)?;
    migrate_landscape_only(&mut c);
    Ok(c)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fractional_fonts_and_signed_layout_round_trip() {
        let mut c = default_config();
        c.items[0].label_sp = 7.5;
        c.items[0].value_sp = 8.25;
        c.items[0].label = "处理器".into();
        c.offset_y_dp = -17;
        c.rows[0].item_spacing_dp = -1.5;
        let portrait = c.portrait_profile.as_mut().unwrap();
        portrait.items[1].offset_x_dp = -8;
        portrait.items[1].show_frequency_unit = false;
        portrait.items[1].bar_usage_gap_dp = 3.5;
        portrait.rows[0].items_per_row = Some(2);
        portrait.rows[1].items_per_row = Some(4);
        c.gpu_bar_colored = true;
        c.landscape_profile.as_mut().unwrap().items_per_row = 6;
        assert_eq!(import_config(&export_config(&c).unwrap()).unwrap(), c);
    }

    #[test]
    fn charging_rules_round_trip_and_validate_targets() {
        let mut config = default_config();
        let original = export_config(&config).unwrap();
        assert!(!original.contains("charging_only"));
        assert_eq!(import_config(&original).unwrap(), config);

        let profile = config.portrait_profile.as_mut().unwrap();
        let index = profile
            .items
            .iter()
            .position(|item| item.id == "battery_current")
            .unwrap();
        profile.items[index].charging_only = true;
        profile.items[index].charging_replaces = "ram".into();
        assert_eq!(
            import_config(&export_config(&config).unwrap()).unwrap(),
            config
        );

        config.portrait_profile.as_mut().unwrap().items[index].charging_replaces =
            "battery_current".into();
        assert!(validate_config(&config).is_err());
    }

    #[test]
    fn default_config_matches_current_backup() {
        let config = default_config();
        assert!(config.enabled);
        assert_eq!(config.items_per_row, 7);
        assert_eq!(config.offset_y_dp, -2);
        assert_eq!(config.power_multiplier, 2.0);
        assert!(config.gpu_bar_colored);
        assert_eq!(config.items[0].label, "CPU");
        assert_eq!(config.items[2].label, "内存");
        assert_eq!(config.items[11].label, " .");
        assert_eq!(config.items[0].order, 0);
        assert_eq!(config.items[5].order, 6);
        assert!(
            !config
                .items
                .iter()
                .find(|i| i.id == "battery_current")
                .unwrap()
                .enabled
        );
        let portrait = config.portrait_profile.as_ref().unwrap();
        let landscape = config.landscape_profile.as_ref().unwrap();
        assert_eq!(portrait.offset_x_dp, -1);
        assert_eq!(portrait.rows[0].items_per_row, Some(13));
        assert_eq!(portrait.items[0].bar_usage_gap_dp, 1.5);
        assert_eq!(landscape.items[0].bar_usage_gap_dp, 2.0);
        for (profile, count) in [(portrait, 6), (landscape, 8)] {
            assert_eq!(profile.items.iter().filter(|i| i.enabled).count(), count);
            assert_eq!((profile.safe_left_dp, profile.safe_right_dp), (0, 0));
            assert!(
                !profile
                    .items
                    .iter()
                    .find(|i| i.id == "battery_current")
                    .unwrap()
                    .enabled
            );
        }
        assert_eq!(
            config.portrait_profile.as_ref().unwrap().rows[0].item_spacing_dp,
            -6.0
        );
        assert_eq!(
            config.portrait_profile.as_ref().unwrap().rows[1].item_spacing_dp,
            -6.0
        );
        assert!(
            !config
                .portrait_profile
                .as_ref()
                .unwrap()
                .items
                .iter()
                .find(|i| i.id == "time")
                .unwrap()
                .enabled
        );
        assert!(
            config
                .landscape_profile
                .as_ref()
                .unwrap()
                .items
                .iter()
                .find(|i| i.id == "time")
                .unwrap()
                .enabled
        );
    }

    #[test]
    fn legacy_backups_without_orientation_profiles_remain_compatible() {
        let mut backup: serde_json::Value =
            serde_json::from_str(&export_config(&default_config()).unwrap()).unwrap();
        let config = backup["config"].as_object_mut().unwrap();
        config.remove("portrait_profile");
        config.remove("landscape_profile");
        let imported = import_config(&backup.to_string()).unwrap();
        assert!(imported.portrait_profile.is_none());
        assert!(imported.landscape_profile.is_none());
    }

    #[test]
    fn legacy_landscape_only_backup_is_migrated_without_losing_custom_spacing() {
        for has_portrait_profile in [true, false] {
            let mut original = default_config();
            original.items[0].landscape_only = true;
            original.rows[0].item_spacing_dp = -4.5;
            if has_portrait_profile {
                original.portrait_profile.as_mut().unwrap().rows[0].item_spacing_dp = -4.5;
            } else {
                original.portrait_profile = None;
            }

            let mut migrated = import_config(&export_config(&original).unwrap()).unwrap();
            assert_eq!(migrated.landscape_profile, original.landscape_profile);
            assert!(!migrated.items[0].landscape_only);
            let portrait = migrated.portrait_profile.as_mut().unwrap();
            assert!(!portrait.items[0].enabled);
            assert_eq!(portrait.rows[0].item_spacing_dp, -4.5);

            portrait.items[0].enabled = true;
            assert_eq!(
                import_config(&export_config(&migrated).unwrap()).unwrap(),
                migrated
            );
        }
    }

    #[test]
    fn invalid_orientation_profiles_are_rejected() {
        let mut config = default_config();
        config.portrait_profile.as_mut().unwrap().items[0].offset_y_dp = 1001;
        assert!(validate_config(&config).is_err());

        let mut config = default_config();
        config.landscape_profile.as_mut().unwrap().rows[0].items_per_row = Some(0);
        assert!(validate_config(&config).is_err());

        let mut backup: serde_json::Value =
            serde_json::from_str(&export_config(&default_config()).unwrap()).unwrap();
        backup["config"]["landscape_profile"]["items"][1]["usage_frequency_gap_dp"] =
            serde_json::json!(101.0);
        assert!(import_config(&backup.to_string()).is_err());

        let mut config = default_config();
        config.portrait_profile.as_mut().unwrap().items[0].offset_left_dp = 1001;
        assert!(validate_config(&config).is_err());
    }

    #[test]
    fn new_settings_round_trip_and_older_backup_fields_default() {
        let mut config = default_config();
        config.cpu_bar_colored = false;
        config.power_multiplier = 1.25;
        config.portrait_profile.as_mut().unwrap().safe_right_dp = 17;
        let item = &mut config.portrait_profile.as_mut().unwrap().items[0];
        item.offset_x_dp = -7;
        item.offset_y_dp = 9;
        assert_eq!(
            import_config(&export_config(&config).unwrap()).unwrap(),
            config
        );

        let mut backup: serde_json::Value =
            serde_json::from_str(&export_config(&default_config()).unwrap()).unwrap();
        assert!(backup["config"].get("allow_systemui_restart").is_none());
        backup["config"]
            .as_object_mut()
            .unwrap()
            .remove("allow_systemui_restart");
        for profile in ["portrait_profile", "landscape_profile"] {
            for item in backup["config"][profile]["items"].as_array_mut().unwrap() {
                let item = item.as_object_mut().unwrap();
                item.remove("offset_left_dp");
                item.remove("offset_right_dp");
                item.remove("offset_up_dp");
                item.remove("offset_down_dp");
            }
        }
        let migrated = import_config(&backup.to_string()).unwrap();
        assert!(migrated.cpu_bar_colored);
        assert_eq!(
            migrated.portrait_profile.unwrap().items[0].offset_left_dp,
            0
        );
    }

    #[test]
    fn old_four_direction_offsets_migrate_to_two_signed_axes() {
        let mut old = default_config();
        let item = &mut old.portrait_profile.as_mut().unwrap().items[0];
        item.offset_x_dp = 3;
        item.offset_y_dp = -2;
        item.offset_left_dp = 7;
        item.offset_right_dp = 4;
        item.offset_up_dp = 2;
        item.offset_down_dp = 9;
        let backup = export_config(&old).unwrap();
        assert!(!backup.contains("offset_left_dp"));
        assert!(!backup.contains("offset_right_dp"));
        assert!(!backup.contains("offset_up_dp"));
        assert!(!backup.contains("offset_down_dp"));

        let migrated = import_config(&backup).unwrap();
        let item = &migrated.portrait_profile.unwrap().items[0];
        assert_eq!(item.offset_x_dp, 0);
        assert_eq!(item.offset_y_dp, 5);
        assert_eq!(item.offset_left_dp, 0);
        assert_eq!(item.offset_right_dp, 0);
    }
    #[test]
    fn invalid_updates_cannot_be_exported_or_imported() {
        let mut c = default_config();
        c.items[1].id = "cpu".into();
        assert!(validate_config(&c).is_err());
        c = default_config();
        c.items[0].value_sp = f32::NAN;
        assert!(export_config(&c).is_err());
        c = default_config();
        c.power_multiplier = f64::INFINITY;
        assert!(validate_config(&c).is_err());
        let text = export_config(&default_config())
            .unwrap()
            .replace("\"interval_ms\": 1000", "\"interval_ms\": 0");
        assert!(import_config(&text).is_err());
    }
    #[test]
    fn reject_foreign_future_and_telemetry_in_backup() {
        let text = export_config(&default_config()).unwrap();
        assert!(import_config(&text.replace("stari-monitor-next", "other-app")).is_err());
        assert!(
            import_config(&text.replacen("\"schema_version\": 1", "\"schema_version\": 2", 1))
                .is_err()
        );
        let mut value: serde_json::Value = serde_json::from_str(&text).unwrap();
        value["telemetry"] = serde_json::json!({"gpu": 130});
        assert!(import_config(&value.to_string()).is_err());
    }
}
