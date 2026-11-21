use prost::Message;
use stari_protocol::wire::{Configuration, State};
use std::{
    fs,
    io::{self, Write},
    path::{Path, PathBuf},
};

#[derive(Clone)]
pub struct Store(pub PathBuf);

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

    pub fn load(&self, user: u32) -> io::Result<(u64, Configuration)> {
        let path = self.file(user);
        let bytes = match fs::read(&path) {
            Ok(bytes) => bytes,
            Err(e) if e.kind() == io::ErrorKind::NotFound => {
                return Ok((0, stari_core::default_config()));
            }
            Err(e) => return Err(e),
        };
        if bytes.len() > stari_protocol::MAX_FRAME {
            return Err(io::Error::other("stored configuration too large"));
        }
        let state = State::decode(bytes.as_slice()).map_err(io::Error::other)?;
        let mut config = state
            .config
            .ok_or_else(|| io::Error::other("stored configuration missing"))?;
        stari_core::validate_config(&config).map_err(io::Error::other)?;
        stari_core::migrate_landscape_only(&mut config);
        Ok((state.revision, config))
    }

    pub fn save(&self, user: u32, revision: u64, config: Configuration) -> io::Result<()> {
        stari_core::validate_config(&config).map_err(io::Error::other)?;
        let bytes = State {
            revision,
            config: Some(config),
            ..Default::default()
        }
        .encode_to_vec();
        let target = self.file(user);
        let temp = target.with_extension("pb.new");
        // A crashed writer can leave only this fixed root-private temporary file.
        if temp.exists() {
            fs::remove_file(&temp)?;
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
        #[cfg(windows)]
        if target.exists() {
            fs::remove_file(&target)?;
        }
        fs::rename(&temp, &target)?;
        sync_directory(&self.0)?;
        Ok(())
    }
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
    #[test]
    fn persist_revision_isolated_users_and_report_corruption() {
        let path = std::env::temp_dir().join(format!("stari-store-{}", std::process::id()));
        let store = Store::initialize(path.clone()).unwrap();
        let mut config = stari_core::default_config();
        config.offset_x_dp = -9;
        store.save(0, 42, config.clone()).unwrap();
        assert_eq!(store.load(0).unwrap(), (42, config));
        assert_eq!(store.load(10).unwrap().0, 0);
        fs::write(store.file(0), b"broken").unwrap();
        assert!(store.load(0).is_err());
        fs::remove_dir_all(path).unwrap();
    }
}
