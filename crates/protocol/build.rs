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
    config
        .compile_protos(&["../../protocol/monitor.proto"], &["../../protocol"])
        .expect("compile protocol");
    println!("cargo:rerun-if-changed=../../protocol/monitor.proto");
}
