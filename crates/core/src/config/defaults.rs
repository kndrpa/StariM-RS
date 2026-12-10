use super::{CONFIG_SCHEMA_VERSION, IDS};
use stari_protocol::wire::{Configuration, DisplayProfile, Item, ItemLayout, Row};

pub const DEFAULT_INTERVAL_MS: u32 = 1_000;

pub fn default_config() -> Configuration {
    let labels = [
        "CPU", "GPU", "内存", "ZRAM", "温度", "功耗", "电压", "电流", "FPS", "Tc", "N", " 时间",
        " ", "电量",
    ];
    let units = [
        "%", "%", "%", "%", "°C", "W", "V", "A", "fps", "°C", "auto", "", "", "%",
    ];
    let mut config = Configuration {
        schema_version: CONFIG_SCHEMA_VERSION,
        enabled: true,
        display_mode: "overlay".into(),
        show_portrait: true,
        show_landscape: true,
        show_screen_off: false,
        burn_in_shift: false,
        text_colors: None,
        bold: true,
        items: IDS
            .iter()
            .enumerate()
            .map(|(i, id)| Item {
                id: (*id).into(),
                label: labels[i].into(),
                label_sp: 7.0,
                value_sp: 7.0,
                interval_ms: DEFAULT_INTERVAL_MS,
                decimals: match *id {
                    "battery_temperature" | "cpu_temperature" => 1,
                    "battery_power" => 3,
                    "battery_current" => 4,
                    "battery_voltage" => 5,
                    "fps" => 6,
                    _ => 0,
                },
                unit: units[i].into(),
                unit_suffix: None,
                frequency_unit_suffix: None,
                ..Default::default()
            })
            .collect(),
        gpu_profile: "auto".into(),
        fps_source: String::new(),
        power_multiplier: 1.0,
        battery_current_milliamps: None,
        clock_pattern: String::new(),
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
        ..Default::default()
    };
    let order = [
        "cpu",
        "gpu",
        "ram",
        "swap",
        "battery_temperature",
        "fps",
        "battery_power",
        "time",
        "date",
        "battery_voltage",
        "battery_current",
        "cpu_temperature",
        "network",
        "battery_level",
    ];
    let mut portrait = DisplayProfile {
        offset_x_dp: -5,
        offset_y_dp: -2,
        rows: vec![Row {
            offset_x_dp: 4,
            item_spacing_dp: 2.0,
            items_per_row: 13,
            ..Default::default()
        }],
        items: order
            .iter()
            .enumerate()
            .map(|(index, &id)| ItemLayout {
                id: id.into(),
                enabled: matches!(
                    id,
                    "cpu"
                        | "gpu"
                        | "ram"
                        | "battery_temperature"
                        | "fps"
                        | "battery_power"
                        | "time"
                ),
                order: index as u32,
                show_bar: matches!(id, "cpu" | "gpu"),
                show_usage: matches!(id, "cpu" | "gpu"),
                show_frequency: matches!(id, "cpu" | "gpu"),
                show_text_label: Some(true),
                show_icon_label: Some(false),
                bar_usage_gap_dp: match id {
                    "cpu" => 1.5,
                    "battery_level" => 0.0,
                    _ => 2.0,
                },
                ..Default::default()
            })
            .collect(),
        ..Default::default()
    };
    let mut landscape = portrait.clone();
    landscape
        .items
        .sort_by_key(|item| (item.id != "time", item.order));
    for (order, item) in landscape.items.iter_mut().enumerate() {
        item.order = order as u32;
        match item.id.as_str() {
            "time" => item.offset_x_dp = -3,
            "swap" => item.enabled = true,
            _ => {}
        }
    }

    portrait.safe_left_dp = 17;
    portrait.safe_right_dp = 17;
    for item in &mut portrait.items {
        match item.id.as_str() {
            "time" => item.enabled = false,
            "battery_voltage" | "battery_current" => item.charging_only = true,
            _ => {}
        }
    }
    config.portrait_profile = Some(portrait);
    config.landscape_profile = Some(landscape);
    config
}
