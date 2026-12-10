mod backup;
mod defaults;
mod validation;

pub use backup::{export_config, import_config};
pub use defaults::{DEFAULT_INTERVAL_MS, default_config};
pub use validation::{validate_config, validate_display_profile};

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
    "battery_level",
];

// RC1 used the same schema with one fewer metric. Preserve old settings and restore points.
pub fn add_battery_level(config: &mut stari_protocol::wire::Configuration) {
    let previous_count = IDS.len() - 1;
    if config.schema_version != CONFIG_SCHEMA_VERSION
        || config.items.len() != previous_count
        || config.items.iter().any(|item| item.id == "battery_level")
        || ![&config.portrait_profile, &config.landscape_profile]
            .iter()
            .all(|profile| {
                profile.as_ref().is_some_and(|profile| {
                    profile.items.len() == previous_count
                        && profile.items.iter().all(|item| item.id != "battery_level")
                })
            })
    {
        return;
    }
    let mut defaults = default_config();
    config.items.push(defaults.items.pop().unwrap());
    for profile in [&mut config.portrait_profile, &mut config.landscape_profile]
        .into_iter()
        .flatten()
    {
        profile.items.push(stari_protocol::wire::ItemLayout {
            id: "battery_level".into(),
            order: previous_count as u32,
            show_text_label: Some(true),
            show_icon_label: Some(false),
            ..Default::default()
        });
    }
}

pub const CONFIG_SCHEMA_VERSION: u32 = 3;

pub fn metric_ids() -> &'static [&'static str] {
    IDS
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
        let portrait = c.portrait_profile.as_mut().unwrap();
        portrait.offset_y_dp = -17;
        portrait.text_shadow = Some(false);
        portrait.text_shadow_strength = Some(500);
        portrait.rows[0].item_spacing_dp = -1.5;
        portrait.items[1].offset_x_dp = -8;
        portrait.items[1].free_positioned = true;
        portrait.items[1].free_x_dp = -90;
        portrait.items[1].free_y_dp = 160;
        portrait.items[1].free_backplate = Some(stari_protocol::wire::MonitorBackplate {
            enabled: true,
            color: 0x80000000,
            auto_size: Some(true),
            ..Default::default()
        });
        portrait.items[1].show_frequency_unit = false;
        portrait.items[1].bar_usage_gap_dp = 3.5;
        portrait.rows[0].items_per_row = 2;
        portrait.rows.push(stari_protocol::wire::Row {
            items_per_row: 4,
            ..Default::default()
        });
        c.gpu_bar_colored = true;
        c.landscape_profile.as_mut().unwrap().rows[0].items_per_row = 6;
        assert_eq!(import_config(&export_config(&c).unwrap()).unwrap(), c);
        c.portrait_profile.as_mut().unwrap().text_shadow_strength = Some(501);
        assert!(validate_config(&c).is_err());
    }

    #[test]
    fn charging_rules_round_trip_and_validate_targets() {
        let mut config = default_config();
        let original = export_config(&config).unwrap();
        assert_eq!(import_config(&original).unwrap(), config);

        let profile = config.landscape_profile.as_mut().unwrap();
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

        config.landscape_profile.as_mut().unwrap().items[index].charging_replaces =
            "battery_current".into();
        assert!(validate_config(&config).is_err());
    }

    #[test]
    fn burn_in_shift_round_trips_and_defaults_off_in_existing_backups() {
        let mut config = default_config();
        assert!(!config.burn_in_shift);
        config.burn_in_shift = true;
        let exported = export_config(&config).unwrap();
        assert!(import_config(&exported).unwrap().burn_in_shift);

        let mut existing: serde_json::Value = serde_json::from_str(&exported).unwrap();
        existing["config"]
            .as_object_mut()
            .unwrap()
            .remove("burn_in_shift");
        assert!(!import_config(&existing.to_string()).unwrap().burn_in_shift);
    }

    #[test]
    fn rc1_backup_keeps_existing_items_and_layout() {
        let mut expected = default_config();
        expected.items[0].label = "自定义 CPU".into();
        expected.portrait_profile.as_mut().unwrap().offset_x_dp = 19;
        let mut rc1: serde_json::Value =
            serde_json::from_str(&export_config(&expected).unwrap()).unwrap();
        let config = &mut rc1["config"];
        config["items"].as_array_mut().unwrap().pop();
        for orientation in ["portrait_profile", "landscape_profile"] {
            config[orientation]["items"].as_array_mut().unwrap().pop();
        }
        let restored = import_config(&rc1.to_string()).unwrap();
        assert_eq!(restored, expected);
    }

    #[test]
    fn battery_current_unit_round_trips_with_auto_as_the_missing_value() {
        let mut config = default_config();
        for unit in [None, Some(false), Some(true)] {
            config.battery_current_milliamps = unit;
            let backup = export_config(&config).unwrap();
            assert_eq!(
                backup.contains("\"battery_current_milliamps\""),
                unit.is_some()
            );
            assert_eq!(
                import_config(&backup).unwrap().battery_current_milliamps,
                unit
            );
        }
    }

    #[test]
    fn default_config_matches_current_backup() {
        let config = default_config();
        assert!(config.enabled);
        assert_eq!(config.power_multiplier, 1.0);
        assert!(config.fps_source.is_empty());
        assert!(config.gpu_bar_colored);
        assert_eq!(config.items[0].label, "CPU");
        assert_eq!(config.items[2].label, "内存");
        assert_eq!(config.items[3].label, "ZRAM");
        assert_eq!(config.items[11].label, " 时间");
        let portrait = config.portrait_profile.as_ref().unwrap();
        let landscape = config.landscape_profile.as_ref().unwrap();
        assert_eq!((portrait.safe_left_dp, portrait.safe_right_dp), (17, 17));
        assert_eq!((landscape.safe_left_dp, landscape.safe_right_dp), (0, 0));
        assert_eq!(landscape.items[0].id, "time");
        assert_eq!(landscape.items[0].offset_x_dp, -3);
        for (profile, count) in [(portrait, 6), (landscape, 8)] {
            assert_eq!(profile.offset_x_dp, -5);
            assert_eq!(profile.rows[0].items_per_row, 13);
            assert_eq!(profile.items.iter().filter(|i| i.enabled).count(), count);
            assert_eq!(
                profile
                    .items
                    .iter()
                    .find(|i| i.id == "cpu")
                    .unwrap()
                    .bar_usage_gap_dp,
                1.5
            );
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
            portrait
                .items
                .iter()
                .filter(|item| item.charging_only)
                .map(|item| item.id.as_str())
                .collect::<Vec<_>>(),
            ["battery_voltage", "battery_current"]
        );
        assert_eq!(portrait.rows[0].item_spacing_dp, 2.0);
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
    fn invalid_orientation_profiles_are_rejected() {
        let mut config = default_config();
        config.portrait_profile.as_mut().unwrap().items[0].offset_y_dp = 1001;
        assert!(validate_config(&config).is_err());

        let mut config = default_config();
        config.landscape_profile.as_mut().unwrap().rows[0].items_per_row = 0;
        assert!(validate_config(&config).is_err());

        let mut backup: serde_json::Value =
            serde_json::from_str(&export_config(&default_config()).unwrap()).unwrap();
        backup["config"]["landscape_profile"]["items"][1]["usage_frequency_gap_dp"] =
            serde_json::json!(101.0);
        assert!(import_config(&backup.to_string()).is_err());

        let mut config = default_config();
        config.portrait_profile = None;
        assert!(validate_config(&config).is_err());
    }

    #[test]
    fn custom_unit_suffixes_and_offsets_round_trip() {
        let mut config = default_config();
        config.cpu_bar_colored = false;
        config.power_multiplier = 1.25;
        let cpu = config
            .items
            .iter_mut()
            .find(|item| item.id == "cpu")
            .unwrap();
        cpu.unit_suffix = Some(String::new());
        cpu.frequency_unit_suffix = Some("mhz".into());
        config.portrait_profile.as_mut().unwrap().safe_right_dp = 17;
        let item = &mut config.portrait_profile.as_mut().unwrap().items[0];
        item.offset_x_dp = -7;
        item.offset_y_dp = 9;
        assert_eq!(
            import_config(&export_config(&config).unwrap()).unwrap(),
            config
        );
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
        let text = export_config(&default_config()).unwrap().replace(
            &format!("\"interval_ms\": {DEFAULT_INTERVAL_MS}"),
            "\"interval_ms\": 0",
        );
        assert!(import_config(&text).is_err());
    }
    #[test]
    fn text_colors_round_trip_independent_of_theme_and_preserve_transparent_black() {
        use stari_protocol::wire::MonitorTextColors;

        let mut config = default_config();
        config.text_colors = Some(MonitorTextColors {
            light: Some(0),
            dark: None,
        });
        assert_eq!(
            import_config(&export_config(&config).unwrap()).unwrap(),
            config
        );
    }

    #[test]
    fn panel_layouts_and_directed_color_ranges_round_trip() {
        use stari_protocol::wire::{PanelLayout, PanelMode, PowerDirection, ValueColorRule};

        let mut config = default_config();
        let mut controls = config.landscape_profile.clone().unwrap();
        controls.offset_y_dp = 72;
        controls.rows[0].alignment = 2;
        controls
            .items
            .iter_mut()
            .find(|item| item.id == "cpu")
            .unwrap()
            .hide_frequency_parentheses = true;
        config.landscape_controls = Some(PanelLayout {
            mode: PanelMode::Independent as i32,
            profile: Some(controls),
        });
        config.portrait_notifications = Some(PanelLayout {
            mode: PanelMode::Hidden as i32,
            profile: None,
        });
        let power = config
            .items
            .iter_mut()
            .find(|item| item.id == "battery_power")
            .unwrap();
        power.value_colors_enabled = true;
        power.value_color_rules = vec![
            ValueColorRule {
                minimum: Some(8.0),
                color: 0xffff0000,
                dark_color: Some(0xffff6633),
                direction: PowerDirection::Discharging as i32,
                ..Default::default()
            },
            ValueColorRule {
                minimum: Some(8.0),
                color: 0xff00ff00,
                direction: PowerDirection::Charging as i32,
                ..Default::default()
            },
        ];
        assert_eq!(
            import_config(&export_config(&config).unwrap()).unwrap(),
            config
        );
        let power = config
            .items
            .iter_mut()
            .find(|item| item.id == "battery_power")
            .unwrap();
        power.value_color_rules[0].direction = PowerDirection::AnyDirection as i32;
        assert!(
            validate_config(&config)
                .unwrap_err()
                .contains("Overlapping")
        );
    }

    #[test]
    fn backplate_backup_and_size_limits() {
        use stari_protocol::wire::MonitorBackplate;

        let mut config = default_config();
        config.portrait_profile.as_mut().unwrap().backplate = Some(MonitorBackplate {
            enabled: true,
            color: 0x80000000,
            width_dp: 300,
            height_dp: 40,
            horizontal_padding_dp: 4,
            vertical_padding_dp: 2,
            corner_radius_dp: 8,
            auto_size: Some(false),
            custom_text_color: true,
            text_color: Some(0xffffbb22),
        });
        assert_eq!(
            import_config(&export_config(&config).unwrap()).unwrap(),
            config
        );
        config
            .portrait_profile
            .as_mut()
            .unwrap()
            .backplate
            .as_mut()
            .unwrap()
            .width_dp = 2001;
        assert!(validate_config(&config).is_err());
    }

    #[test]
    fn custom_icons_for_all_metrics_fit_in_a_layout_backup() {
        use stari_protocol::wire::{LabelIcon, PanelLayout, PanelMode};

        let mut config = default_config();
        let pixels = "_".repeat(5461) + "w==";
        for item in &mut config.items {
            item.hide_text_label = true;
            item.label_icon = Some(LabelIcon {
                enabled: true,
                size_dp: 40,
                custom_argb: pixels.clone(),
            });
        }
        let panel = PanelLayout {
            mode: PanelMode::Independent as i32,
            profile: config.landscape_profile.clone().map(|mut profile| {
                profile.items[0].show_text_label = Some(false);
                profile.items[0].show_icon_label = Some(true);
                profile
            }),
        };
        config.portrait_controls = Some(panel.clone());
        config.portrait_notifications = Some(panel.clone());
        config.landscape_controls = Some(panel.clone());
        config.landscape_notifications = Some(panel);
        let backup = export_config(&config).unwrap();
        assert_eq!(import_config(&backup).unwrap(), config);

        let icon = config.items[0].label_icon.as_mut().unwrap();
        icon.custom_argb.replace_range(..1, "é");
        assert!(validate_config(&config).is_err());
    }

    #[test]
    fn reject_foreign_future_and_telemetry_in_backup() {
        let text = export_config(&default_config()).unwrap();
        assert!(import_config(&text.replace("starim-rs-monitor", "other-app")).is_err());
        assert!(
            import_config(&text.replacen("\"schema_version\": 3", "\"schema_version\": 2", 1))
                .is_err()
        );
        let mut value: serde_json::Value = serde_json::from_str(&text).unwrap();
        let mut old = value.clone();
        old["format"] = serde_json::json!("stari-monitor-next");
        old["schema_version"] = serde_json::json!(1);
        assert!(import_config(&old.to_string()).is_err());
        value["telemetry"] = serde_json::json!({"gpu": 130});
        assert!(import_config(&value.to_string()).is_err());
    }
}
