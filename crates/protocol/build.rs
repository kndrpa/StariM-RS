fn main() {
    let protoc = protoc_bin_vendored::protoc_bin_path().expect("protoc binary");
    let mut config = prost_build::Config::new();
    config.protoc_executable(protoc);
    for message in [
        "Configuration",
        "MonitorTextColors",
        "PanelLayout",
        "DisplayProfile",
        "MonitorBackplate",
        "ItemLayout",
        "Item",
        "LabelIcon",
        "Row",
        "ValueColorRule",
    ] {
        config.type_attribute(
            format!(".stari.v3.{message}"),
            "#[derive(serde::Serialize, serde::Deserialize)] #[serde(deny_unknown_fields)]",
        );
    }
    for field in [
        "Configuration.burn_in_shift",
        "Configuration.clock_pattern",
        "DisplayProfile.scale_percent",
        "DisplayProfile.text_scale_percent",
        "DisplayProfile.graphics_scale_percent",
        "DisplayProfile.spacing_scale_percent",
        "DisplayProfile.text_shadow",
        "DisplayProfile.text_shadow_strength",
        "MonitorBackplate.auto_size",
        "MonitorBackplate.custom_text_color",
        "MonitorBackplate.text_color",
        "ItemLayout.cpu_frequency_mode",
        "ItemLayout.hide_frequency_parentheses",
        "ItemLayout.show_text_label",
        "ItemLayout.show_icon_label",
        "ItemLayout.free_positioned",
        "ItemLayout.free_x_dp",
        "ItemLayout.free_y_dp",
        "ItemLayout.free_backplate",
        "Item.frequency_unit",
        "Item.frequency_use_tilde",
        "Item.label_separator",
        "Item.text_weight",
        "Item.value_colors_enabled",
        "Item.value_color_rules",
        "Item.color_label",
        "Item.hide_text_label",
        "LabelIcon.custom_argb",
        "Row.alignment",
    ] {
        config.field_attribute(format!(".stari.v3.{field}"), "#[serde(default)]");
    }
    config.field_attribute(
        ".stari.v3.Configuration.battery_current_milliamps",
        "#[serde(default, skip_serializing_if = \"Option::is_none\")]",
    );
    config
        .compile_protos(&["../../protocol/monitor.proto"], &["../../protocol"])
        .expect("compile protocol");
    println!("cargo:rerun-if-changed=../../protocol/monitor.proto");
}
