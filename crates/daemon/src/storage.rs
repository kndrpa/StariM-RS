use prost::Message;
use stari_protocol::wire::Configuration;
use std::{
    fs,
    io::{self, Read, Write},
    path::{Path, PathBuf},
};

#[derive(Clone)]
pub struct Store(pub PathBuf);

#[derive(Clone, Message)]
struct StoredSettings {
    #[prost(uint64, tag = "1")]
    revision: u64,
    #[prost(message, optional, tag = "2")]
    config: Option<Configuration>,
    #[prost(message, optional, tag = "3")]
    checkpoint: Option<Configuration>,
    #[prost(string, tag = "4")]
    notice: String,
    #[prost(uint64, tag = "5")]
    reserved_revision: u64,
}

pub(crate) struct Settings {
    pub(crate) revision: u64,
    pub(crate) config: Configuration,
    pub(crate) checkpoint: Option<Configuration>,
    pub(crate) notice: String,
}

impl From<Settings> for StoredSettings {
    fn from(settings: Settings) -> Self {
        Self {
            revision: settings.revision,
            config: Some(settings.config),
            checkpoint: settings.checkpoint,
            notice: settings.notice,
            reserved_revision: 0,
        }
    }
}

impl StoredSettings {
    fn into_settings(self) -> io::Result<Settings> {
        let config = self
            .config
            .ok_or_else(|| invalid_data("Stored configuration is missing"))?;
        Ok(Settings {
            revision: self.revision,
            config,
            checkpoint: self.checkpoint,
            notice: self.notice,
        })
    }
}

impl Store {
    pub fn initialize(path: PathBuf) -> io::Result<Self> {
        if fs::symlink_metadata(&path).is_ok_and(|m| m.file_type().is_symlink()) {
            return Err(io::Error::other("data directory must not be a symlink"));
        }
        fs::create_dir_all(&path)?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            fs::set_permissions(&path, fs::Permissions::from_mode(0o700))?;
        }
        Ok(Self(path))
    }

    fn file(&self, user: u32) -> PathBuf {
        self.0.join(format!("user-{user}.pb"))
    }

    fn previous_file(&self, user: u32) -> PathBuf {
        self.0.join(format!("user-{user}.previous.pb"))
    }

    #[cfg(test)]
    pub(crate) fn load(&self, user: u32) -> io::Result<(u64, Configuration)> {
        self.load_settings(user)
            .map(|settings| (settings.revision, settings.config))
    }

    pub(crate) fn load_settings(&self, user: u32) -> io::Result<Settings> {
        let target = self.file(user);
        let previous_path = self.previous_file(user);
        let stored = match read_record(&target) {
            Ok(record) => record,
            Err(primary) if recoverable(&primary) => {
                let mut previous = match read_record(&previous_path) {
                    Ok(previous) => previous,
                    Err(backup)
                        if primary.kind() == io::ErrorKind::NotFound
                            && backup.kind() == io::ErrorKind::NotFound =>
                    {
                        return Ok(Settings {
                            revision: 0,
                            config: stari_core::default_config(),
                            checkpoint: None,
                            notice: String::new(),
                        });
                    }
                    Err(backup) => {
                        return Err(io::Error::new(
                            primary.kind(),
                            format!("Primary settings: {primary}; previous settings: {backup}"),
                        ));
                    }
                };
                let revision = next_revision(previous.revision.max(previous.reserved_revision))?;
                previous.reserved_revision = revision;
                write_record(&self.0, &previous_path, &previous)?;
                previous.revision = revision;
                previous.reserved_revision = 0;
                previous.notice = "recovered_previous".into();
                write_record(&self.0, &target, &previous)?;
                previous
            }
            Err(error) => return Err(error),
        };

        stored.into_settings()
    }

    pub(crate) fn save_settings(
        &self,
        user: u32,
        old: Settings,
        new: Settings,
    ) -> io::Result<Settings> {
        // The service validates the incoming config and supplies the previous committed settings.
        let mut previous: StoredSettings = old.into();
        previous.reserved_revision = new.revision;
        let record: StoredSettings = new.into();
        write_record(&self.0, &self.previous_file(user), &previous)?;
        write_record(&self.0, &self.file(user), &record)?;
        record.into_settings()
    }
}

fn next_revision(revision: u64) -> io::Result<u64> {
    revision
        .checked_add(1)
        .ok_or_else(|| io::Error::other("Revision exhausted"))
}

fn recoverable(error: &io::Error) -> bool {
    matches!(
        error.kind(),
        io::ErrorKind::NotFound | io::ErrorKind::InvalidData
    )
}

fn invalid_data(error: impl Into<String>) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, error.into())
}

fn read_record(path: &Path) -> io::Result<StoredSettings> {
    let file = fs::File::open(path)?;
    let mut bytes = Vec::new();
    file.take(stari_protocol::MAX_FRAME as u64 + 1)
        .read_to_end(&mut bytes)?;
    if bytes.len() > stari_protocol::MAX_FRAME {
        return Err(invalid_data("Stored configuration is too large"));
    }
    let mut record = StoredSettings::decode(bytes.as_slice())
        .map_err(|error| invalid_data(error.to_string()))?;
    let config = record
        .config
        .as_mut()
        .ok_or_else(|| invalid_data("Stored configuration is missing"))?;
    if config.schema_version > stari_core::CONFIG_SCHEMA_VERSION {
        return Err(io::Error::new(
            io::ErrorKind::Unsupported,
            "Stored configuration is from a newer version",
        ));
    }
    stari_core::add_battery_level(config);
    stari_core::validate_config(config).map_err(invalid_data)?;
    if let Some(checkpoint) = record.checkpoint.as_mut() {
        stari_core::add_battery_level(checkpoint);
    }
    if record
        .checkpoint
        .as_ref()
        .is_some_and(|checkpoint| stari_core::validate_config(checkpoint).is_err())
    {
        record.checkpoint = None;
        record.notice = "checkpoint_invalid".into();
    }
    Ok(record)
}

fn write_record(directory: &Path, target: &Path, record: &StoredSettings) -> io::Result<()> {
    let bytes = record.encode_to_vec();
    if bytes.len() > stari_protocol::MAX_FRAME {
        return Err(invalid_data("Stored configuration is too large"));
    }
    let temp = target.with_extension("pb.new");
    match fs::remove_file(&temp) {
        Ok(()) => {}
        Err(error) if error.kind() == io::ErrorKind::NotFound => {}
        Err(error) => return Err(error),
    }
    let mut options = fs::OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    let mut file = options.open(&temp)?;
    file.write_all(&bytes)?;
    file.sync_all()?;
    drop(file);
    fs::rename(&temp, target)?;
    if let Err(error) = sync_directory(directory) {
        // The rename already committed the visible state. Keep the in-memory revision in sync.
        tracing::warn!(path = %target.display(), %error, "Settings saved but directory sync failed");
    }
    Ok(())
}

fn sync_directory(path: &Path) -> io::Result<()> {
    #[cfg(unix)]
    fs::File::open(path)?.sync_all()?;
    #[cfg(not(unix))]
    let _ = path;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn settings(revision: u64, offset: i32) -> Settings {
        let mut config = stari_core::default_config();
        config.portrait_profile.as_mut().unwrap().offset_x_dp = offset;
        Settings {
            revision,
            config,
            checkpoint: None,
            notice: String::new(),
        }
    }

    #[test]
    fn recovers_previous_revision_without_reusing_the_lost_revision() {
        let path = std::env::temp_dir().join(format!("stari-store-{}", std::process::id()));
        let store = Store::initialize(path.clone()).unwrap();
        store
            .save_settings(0, settings(41, 1), settings(42, -9))
            .unwrap();
        assert_eq!(store.load(0).unwrap(), (42, settings(42, -9).config));
        store
            .save_settings(0, settings(42, -9), settings(43, 12))
            .unwrap();
        assert_eq!(store.load(0).unwrap(), (43, settings(43, 12).config));
        assert_eq!(store.load(10).unwrap().0, 0);
        fs::write(store.file(0), b"broken").unwrap();
        let recovered = store.load_settings(0).unwrap();
        assert_eq!(recovered.revision, 44);
        assert_eq!(recovered.config.portrait_profile.unwrap().offset_x_dp, -9);
        assert_eq!(recovered.notice, "recovered_previous");
        assert_eq!(store.load_settings(0).unwrap().notice, "recovered_previous");
        fs::write(store.file(0), b"broken again").unwrap();
        assert_eq!(store.load(0).unwrap().0, 45);
        fs::write(store.file(0), b"broken primary").unwrap();
        fs::write(store.previous_file(0), b"broken previous").unwrap();
        assert_eq!(
            store.load(0).unwrap_err().kind(),
            io::ErrorKind::InvalidData
        );
        assert_eq!(fs::read(store.file(0)).unwrap(), b"broken primary");
        assert_eq!(
            fs::read(store.previous_file(0)).unwrap(),
            b"broken previous"
        );
        fs::remove_dir_all(path).unwrap();
    }

    #[test]
    fn preserves_newer_configuration_without_falling_back() {
        let path = std::env::temp_dir().join(format!("stari-store-future-{}", std::process::id()));
        let store = Store::initialize(path.clone()).unwrap();
        store
            .save_settings(0, settings(42, 7), settings(43, 8))
            .unwrap();
        let mut future: StoredSettings = settings(44, 9).into();
        future.config.as_mut().unwrap().schema_version = stari_core::CONFIG_SCHEMA_VERSION + 1;
        write_record(&store.0, &store.file(0), &future).unwrap();
        let before = fs::read(store.file(0)).unwrap();
        assert_eq!(
            store.load(0).unwrap_err().kind(),
            io::ErrorKind::Unsupported
        );
        assert_eq!(fs::read(store.file(0)).unwrap(), before);
        fs::remove_dir_all(path).unwrap();
    }

    #[test]
    fn preserves_active_settings_after_failed_or_interrupted_writes() {
        let path =
            std::env::temp_dir().join(format!("stari-store-interrupted-{}", std::process::id()));
        let store = Store::initialize(path.clone()).unwrap();
        store
            .save_settings(0, settings(41, 1), settings(42, 7))
            .unwrap();
        let temp = store.file(0).with_extension("pb.new");
        fs::create_dir(&temp).unwrap();
        assert!(
            store
                .save_settings(0, settings(42, 7), settings(43, 8))
                .is_err()
        );
        assert_eq!(store.load(0).unwrap(), (42, settings(42, 7).config));
        fs::remove_dir(&temp).unwrap();
        fs::write(&temp, b"interrupted write").unwrap();
        store
            .save_settings(0, settings(42, 7), settings(43, 8))
            .unwrap();
        assert_eq!(store.load(0).unwrap(), (43, settings(43, 8).config));
        assert!(!temp.exists());
        fs::remove_dir_all(path).unwrap();
    }
}
