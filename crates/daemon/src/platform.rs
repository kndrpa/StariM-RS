use std::{
    io,
    time::{SystemTime, UNIX_EPOCH},
};

pub fn boottime_ms() -> u64 {
    #[cfg(any(target_os = "android", target_os = "linux"))]
    {
        let mut time = libc::timespec {
            tv_sec: 0,
            tv_nsec: 0,
        };
        // SAFETY: clock_gettime writes to a valid timespec and owns no resources.
        if unsafe { libc::clock_gettime(libc::CLOCK_BOOTTIME, &mut time) } == 0 {
            return time.tv_sec as u64 * 1000 + time.tv_nsec as u64 / 1_000_000;
        }
    }
    static START: std::sync::OnceLock<std::time::Instant> = std::sync::OnceLock::new();
    START
        .get_or_init(std::time::Instant::now)
        .elapsed()
        .as_millis() as u64
}

pub fn session() -> String {
    format!(
        "{:x}-{:x}",
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos(),
        std::process::id()
    )
}

pub fn device() -> String {
    #[cfg(target_os = "android")]
    {
        unsafe extern "C" {
            fn __system_property_get(
                name: *const libc::c_char,
                value: *mut libc::c_char,
            ) -> libc::c_int;
        }
        fn property(name: &std::ffi::CStr) -> String {
            let mut value = [0u8; 92]; // Android PROP_VALUE_MAX, including terminator.
            // SAFETY: name is NUL-terminated and bionic writes at most PROP_VALUE_MAX.
            let len = unsafe { __system_property_get(name.as_ptr(), value.as_mut_ptr().cast()) }
                .max(0) as usize;
            String::from_utf8_lossy(&value[..len.min(91)]).into_owned()
        }
        format!(
            "{} / Android {} / {}",
            property(c"ro.product.model"),
            property(c"ro.build.version.release"),
            std::env::consts::ARCH
        )
    }
    #[cfg(not(target_os = "android"))]
    format!("{} / {}", std::env::consts::OS, std::env::consts::ARCH)
}

pub struct Lock(#[allow(dead_code)] std::fs::File);
impl Lock {
    pub fn acquire(path: &std::path::Path) -> io::Result<Self> {
        let file = std::fs::OpenOptions::new()
            .create(true)
            .truncate(false)
            .read(true)
            .write(true)
            .open(path)?;
        #[cfg(unix)]
        {
            use std::os::fd::AsRawFd;
            // SAFETY: fd remains owned by Lock; flock does not take ownership.
            if unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) } != 0 {
                return Err(io::Error::last_os_error());
            }
        }
        Ok(Self(file))
    }
}
