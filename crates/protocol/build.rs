fn main() {
    let protoc = protoc_bin_vendored::protoc_bin_path().expect("protoc binary");
    prost_build::Config::new()
        .protoc_executable(protoc)
        .compile_protos(&["../../protocol/monitor.proto"], &["../../protocol"])
        .expect("compile protocol");
    println!("cargo:rerun-if-changed=../../protocol/monitor.proto");
}
