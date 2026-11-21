#![cfg(not(target_os = "android"))]

use prost::Message;
use stari_protocol::wire::{self as w, request, response};
use std::{
    io::{Read, Write},
    path::Path,
    process::{Child, Command, Stdio},
};

struct Process(Child);
impl Process {
    fn start(path: &Path) -> Self {
        Self(
            Command::new(env!("CARGO_BIN_EXE_stari-daemon"))
                .args(["--stdio", "--data-dir"])
                .arg(path)
                .stdin(Stdio::piped())
                .stdout(Stdio::piped())
                .stderr(Stdio::null())
                .spawn()
                .unwrap(),
        )
    }
    fn request(&mut self, id: u64, body: request::Body) -> response::Body {
        self.request_at(id, body, None)
    }
    fn request_at(
        &mut self,
        id: u64,
        body: request::Body,
        revision: Option<u64>,
    ) -> response::Body {
        let bytes = w::Request {
            id,
            expected_revision: revision,
            body: Some(body),
        }
        .encode_to_vec();
        let input = self.0.stdin.as_mut().unwrap();
        input
            .write_all(&(bytes.len() as u32).to_be_bytes())
            .unwrap();
        input.write_all(&bytes).unwrap();
        input.flush().unwrap();
        for _ in 0..32 {
            let output = self.0.stdout.as_mut().unwrap();
            let mut length = [0; 4];
            output.read_exact(&mut length).unwrap();
            let size = u32::from_be_bytes(length) as usize;
            assert!((1..=stari_protocol::MAX_FRAME).contains(&size));
            let mut bytes = vec![0; size];
            output.read_exact(&mut bytes).unwrap();
            let message = w::Response::decode(bytes.as_slice()).unwrap();
            if message.id == id {
                return message.body.unwrap();
            }
        }
        panic!("No matching response");
    }
    fn hello(&mut self) -> w::State {
        let response::Body::State(state) = self.request(
            1,
            request::Body::Hello(w::Hello {
                protocol_version: 1,
                client_name: "integration-test".into(),
                client_version: "test".into(),
            }),
        ) else {
            panic!("Hello rejected")
        };
        state
    }
}
impl Drop for Process {
    fn drop(&mut self) {
        let _ = self.0.kill();
        let _ = self.0.wait();
    }
}

#[test]
fn executable_restart_keeps_committed_settings_and_uses_new_session() {
    let path = std::env::temp_dir().join(format!("stari-process-{}", std::process::id()));
    let mut first = Process::start(&path);
    let state = first.hello();
    assert_eq!(state.protocol_version, 1);
    assert_eq!(state.revision, 0);
    let preview = w::Response::decode(
        include_bytes!("../../../android/app/src/main/assets/preview-state.pb").as_slice(),
    )
    .unwrap();
    let Some(response::Body::State(preview)) = preview.body else {
        panic!("Preview asset is not a state");
    };
    assert_eq!(state.config, preview.config);
    let session = state.session_id;
    let mut config = state.config.unwrap();
    config.offset_y_dp = -37;
    assert!(matches!(
        first.request(
            2,
            request::Body::SetConfig(w::ConfigChange {
                expected_revision: 0,
                config: Some(config.clone())
            })
        ),
        response::Body::State(w::State { revision: 1, .. })
    ));
    let response::Body::ExportedConfig(backup) =
        first.request(3, request::Body::ExportConfig(true))
    else {
        panic!("Export failed")
    };
    assert_eq!(stari_core::import_config(&backup).unwrap(), config);
    // Abrupt stop models daemon replacement after an acknowledged durable commit.
    drop(first);
    let mut second = Process::start(&path);
    let restored = second.hello();
    assert_ne!(restored.session_id, session);
    assert_eq!(restored.revision, 1);
    assert_eq!(restored.config.unwrap(), config);
    assert!(restored.samples.is_empty());
    drop(second);
    std::fs::remove_dir_all(path).unwrap();
}

#[test]
fn import_and_reset_reject_missing_or_stale_revisions_without_writing() {
    let path = std::env::temp_dir().join(format!("stari-cas-process-{}", std::process::id()));
    let mut process = Process::start(&path);
    let initial = process.hello();
    let defaults = initial.config.unwrap();
    // Explicit revision zero is valid, while an omitted revision is not.
    assert!(matches!(
        process.request_at(2, request::Body::ResetConfig(true), Some(0)),
        response::Body::State(w::State { revision: 1, .. })
    ));
    let mut changed = defaults.clone();
    changed.offset_x_dp = 53;
    let backup = stari_core::export_config(&changed).unwrap();
    for command in [
        request::Body::ResetConfig(true),
        request::Body::ImportConfig(backup.clone()),
    ] {
        for (revision, expected_code) in
            [(None, "REVISION_REQUIRED"), (Some(0), "REVISION_CONFLICT")]
        {
            assert!(matches!(
                process.request_at(3, command.clone(), revision),
                response::Body::Error(w::Failure { code, current_revision: 1, .. }) if code == expected_code
            ));
            let response::Body::State(state) = process.request(4, request::Body::GetState(true))
            else {
                panic!("State missing")
            };
            assert_eq!(state.revision, 1);
            assert_eq!(state.config.unwrap(), defaults);
        }
    }
    assert!(matches!(
        process.request_at(5, request::Body::ImportConfig(backup), Some(1)),
        response::Body::State(w::State { revision: 2, config: Some(config), .. }) if config == changed
    ));
    // A second client could still hold revision 1; it must not reset the imported settings.
    assert!(matches!(
        process.request_at(6, request::Body::ResetConfig(true), Some(1)),
        response::Body::Error(w::Failure { code, .. }) if code == "REVISION_CONFLICT"
    ));
    drop(process);
    let mut process = Process::start(&path);
    let restored = process.hello();
    assert_eq!(restored.revision, 2);
    assert_eq!(restored.config.unwrap(), changed);
    assert!(matches!(
        process.request_at(7, request::Body::ResetConfig(true), Some(2)),
        response::Body::State(w::State { revision: 3, config: Some(config), .. }) if config == defaults
    ));
    drop(process);
    std::fs::remove_dir_all(path).unwrap();
}
