fn main() {
    let protoc = protoc_bin_vendored::protoc_bin_path().expect("protoc binary");
    let mut config = prost_build::Config::new();
    config.protoc_executable(protoc);
    for message in [
        "Configuration",
        "MonitorTextColors",
        "DisplayProfile",
        "ItemLayout",
        "Item",
        "Row",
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
        "ItemLayout.cpu_frequency_mode",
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
