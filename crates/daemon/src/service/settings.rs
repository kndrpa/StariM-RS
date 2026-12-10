use super::{Shared, User, failure, reply};
use crate::storage::Settings;
use serde_json::json;
use stari_protocol::wire::{self as w, request, response};
use std::io;

pub(super) async fn load_user(shared: &Shared, user: u32) -> io::Result<()> {
    let (store, gate) = {
        let s = shared.lock().await;
        if s.users.contains_key(&user) {
            return Ok(());
        }
        (s.store.clone(), s.commit.clone())
    };
    let _guard = gate.lock().await;
    if shared.lock().await.users.contains_key(&user) {
        return Ok(());
    }
    let settings = tokio::task::spawn_blocking(move || store.load_settings(user))
        .await
        .map_err(io::Error::other)??;
    shared.lock().await.users.insert(
        user,
        User {
            revision: settings.revision,
            config: settings.config,
            config_checkpoint: settings.checkpoint,
            config_notice: settings.notice,
            samples: Default::default(),
            host: None,
            foreground_generation: 0,
            layout_preview: None,
            last_sampled: Default::default(),
            fps_requested: false,
            layer_fps: None,
            capture: Default::default(),
            capture_change: Default::default(),
            capture_layer_fps: None,
            timeline: Default::default(),
        },
    );
    Ok(())
}

pub(super) async fn handle(
    shared: &Shared,
    key: u64,
    user: u32,
    id: u64,
    revision: u64,
    expected_revision: Option<u64>,
    body: request::Body,
) -> w::Response {
    match body {
        request::Body::ExportConfig(_) => {
            let config = shared.lock().await.users[&user].config.clone();
            match stari_core::export_config(&config) {
                Ok(json) => reply(id, response::Body::ExportedConfig(json)),
                Err(e) => failure(id, "EXPORT", e, revision),
            }
        }
        request::Body::SetConfig(change) => {
            let Some(config) = change.config else {
                return failure(id, "VALIDATION", "Configuration missing", revision);
            };
            commit(
                shared,
                key,
                user,
                id,
                change.expected_revision,
                SettingsChange::Replace(config),
            )
            .await
        }
        request::Body::ResetConfig(_) => {
            let Some(expected) = expected_revision else {
                return failure(
                    id,
                    "REVISION_REQUIRED",
                    "Refresh settings and send the observed revision",
                    revision,
                );
            };
            commit(
                shared,
                key,
                user,
                id,
                expected,
                SettingsChange::Checkpoint(stari_core::default_config()),
            )
            .await
        }
        request::Body::ImportConfig(json) => {
            let Some(expected) = expected_revision else {
                return failure(
                    id,
                    "REVISION_REQUIRED",
                    "Refresh settings and send the observed revision",
                    revision,
                );
            };
            match stari_core::import_config(&json) {
                Ok(config) => {
                    commit(
                        shared,
                        key,
                        user,
                        id,
                        expected,
                        SettingsChange::Checkpoint(config),
                    )
                    .await
                }
                Err(e) => failure(id, "VALIDATION", e, revision),
            }
        }
        request::Body::RestoreConfig(_) => {
            let Some(expected) = expected_revision else {
                return failure(
                    id,
                    "REVISION_REQUIRED",
                    "Refresh settings and send the observed revision",
                    revision,
                );
            };
            commit(shared, key, user, id, expected, SettingsChange::Restore).await
        }
        _ => unreachable!("Only settings requests are dispatched here"),
    }
}

enum SettingsChange {
    Replace(w::Configuration),
    Checkpoint(w::Configuration),
    Restore,
}

async fn commit(
    shared: &Shared,
    key: u64,
    user: u32,
    id: u64,
    expected: u64,
    change: SettingsChange,
) -> w::Response {
    let gate = shared.lock().await.commit.clone();
    let _guard = gate.lock().await;
    let (store, old) = {
        let s = shared.lock().await;
        let state = &s.users[&user];
        (
            s.store.clone(),
            Settings {
                revision: state.revision,
                config: state.config.clone(),
                checkpoint: state.config_checkpoint.clone(),
                notice: state.config_notice.clone(),
            },
        )
    };
    let revision = old.revision;
    if expected != revision {
        return failure(
            id,
            "REVISION_CONFLICT",
            "Refresh settings before saving",
            revision,
        );
    }
    let operation = match &change {
        SettingsChange::Replace(_) => "edit",
        SettingsChange::Checkpoint(_) => "import_or_reset",
        SettingsChange::Restore => "restore",
    };
    let (config, checkpoint, notice) = match change {
        SettingsChange::Replace(config) => (config, old.checkpoint.clone(), String::new()),
        SettingsChange::Checkpoint(config) => (config, Some(old.config.clone()), String::new()),
        SettingsChange::Restore => {
            let Some(config) = old.checkpoint.clone() else {
                return failure(
                    id,
                    "NO_CHECKPOINT",
                    "No recoverable configuration checkpoint",
                    revision,
                );
            };
            (
                config,
                Some(old.config.clone()),
                "restored_checkpoint".into(),
            )
        }
    };
    if let Err(error) = stari_core::validate_config(&config) {
        return failure(id, "VALIDATION", error, revision);
    }
    if config == old.config {
        return shared.lock().await.state(user, key, id);
    }
    let Some(next_revision) = revision.checked_add(1) else {
        return failure(id, "STORAGE", "Revision exhausted", revision);
    };
    let update = Settings {
        revision: next_revision,
        config,
        checkpoint,
        notice,
    };
    let saved = tokio::task::spawn_blocking(move || store.save_settings(user, old, update))
        .await
        .map_err(io::Error::other)
        .and_then(std::convert::identity);
    let committed = match saved {
        Ok(settings) => settings,
        Err(error) => {
            return failure(
                id,
                "STORAGE",
                format!("Could not save configuration: {error}"),
                revision,
            );
        }
    };
    let config = committed.config;
    let mut s = shared.lock().await;
    let u = s.users.get_mut(&user).unwrap();
    let gpu_changed = u.config.gpu_profile != config.gpu_profile;
    let power_changed = u.config.power_multiplier != config.power_multiplier;
    let current_unit_changed =
        u.config.battery_current_milliamps != config.battery_current_milliamps;
    let fps_changed = u.config.fps_source != config.fps_source;
    let changed = [
        ("monitor", u.config.enabled != config.enabled),
        ("mode", u.config.display_mode != config.display_mode),
        (
            "orientation",
            u.config.show_portrait != config.show_portrait
                || u.config.show_landscape != config.show_landscape,
        ),
        (
            "screen_off",
            u.config.show_screen_off != config.show_screen_off,
        ),
        (
            "portrait_layout",
            u.config.portrait_profile != config.portrait_profile
                || u.config.portrait_notifications != config.portrait_notifications
                || u.config.portrait_controls != config.portrait_controls,
        ),
        (
            "landscape_layout",
            u.config.landscape_profile != config.landscape_profile
                || u.config.landscape_notifications != config.landscape_notifications
                || u.config.landscape_controls != config.landscape_controls,
        ),
        ("items", u.config.items != config.items),
        ("home", u.config.home_enabled != config.home_enabled),
    ]
    .into_iter()
    .filter_map(|(name, changed)| changed.then_some(name))
    .collect::<Vec<_>>();
    let current_values = json!({"enabled": config.enabled, "mode": config.display_mode,
        "fps_source": config.fps_source, "gpu_profile": config.gpu_profile, "power_multiplier": config.power_multiplier, "battery_current_milliamps": config.battery_current_milliamps});
    for (id, changed) in [
        ("gpu", gpu_changed),
        ("battery_power", power_changed || current_unit_changed),
        ("battery_current", current_unit_changed),
        ("fps", fps_changed),
    ] {
        if changed {
            u.samples.remove(id);
            u.last_sampled.remove(id);
            u.timeline.diagnostic_samples.remove(id);
        }
    }
    if fps_changed {
        u.layer_fps = None;
    }
    u.revision = next_revision;
    u.config = config;
    u.config_checkpoint = committed.checkpoint;
    u.config_notice = committed.notice;
    s.timeline.record(
        user,
        "settings_saved",
        json!({
            "operation": operation, "revision": next_revision, "previous_revision": revision,
            "fps_source_changed": fps_changed, "gpu_source_changed": gpu_changed,
            "power_multiplier_changed": power_changed,
            "battery_current_unit_changed": current_unit_changed,
            "changed": changed, "current": current_values,
        }),
    );
    if gpu_changed || power_changed || current_unit_changed || fps_changed {
        for peer in s.peers.values().filter(|p| p.user == user) {
            peer.telemetry.send_replace(None);
        }
    }
    s.broadcast_state(user);
    s.clear_layout(user);
    s.sampler_wakeup.send_replace(());
    s.state(user, key, id)
}
