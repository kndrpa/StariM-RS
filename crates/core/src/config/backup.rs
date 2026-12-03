use super::validate_config;
use serde::{Deserialize, Serialize};
use stari_protocol::wire::Configuration;

const FORMAT: &str = "starim-rs-monitor";
const MAX_BACKUP_BYTES: usize = 128 * 1024;

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Backup<T> {
    format: String,
    config: T,
}

pub fn export_config(config: &Configuration) -> Result<String, String> {
    validate_config(config)?;
    serde_json::to_string_pretty(&Backup {
        format: FORMAT.into(),
        config,
    })
    .map_err(|error| error.to_string())
}

pub fn import_config(json: &str) -> Result<Configuration, String> {
    if json.len() > MAX_BACKUP_BYTES {
        return Err("Configuration backup exceeds 128 KiB".into());
    }
    let mut backup: Backup<Configuration> =
        serde_json::from_str(json).map_err(|error| format!("Invalid backup: {error}"))?;
    if backup.format != FORMAT {
        return Err("Unsupported backup format".into());
    }
    super::add_battery_level(&mut backup.config);
    validate_config(&backup.config)?;
    Ok(backup.config)
}
