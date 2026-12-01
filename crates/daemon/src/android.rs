//! JNI is only loaded inside libsu's independent root process. Binder supplies
//! both the authenticated UID and an anonymous socket FD; no named root socket
//! or SELinux policy injection is needed by the APK clients.
use crate::{platform, service, storage::Store};
use std::{
    ffi::{CString, c_char, c_int, c_void},
    io::{self, Write},
    os::fd::FromRawFd,
    os::unix::net::UnixStream,
    sync::{Arc, OnceLock, mpsc as blocking},
};
use tokio::sync::{Mutex, mpsc};

struct Session {
    stream: UnixStream,
    uid: u32,
    system_ui: bool,
}
static BACKEND: OnceLock<Result<mpsc::Sender<Session>, i32>> = OnceLock::new();

#[link(name = "log")]
unsafe extern "C" {
    fn __android_log_write(priority: c_int, tag: *const c_char, text: *const c_char) -> c_int;
}

struct AndroidLog;

impl Write for AndroidLog {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        if let Ok(text) = CString::new(bytes) {
            const ANDROID_LOG_WARN: c_int = 5;
            // SAFETY: Both strings are NUL-terminated and valid for the duration of the call.
            unsafe { __android_log_write(ANDROID_LOG_WARN, c"StariNext".as_ptr(), text.as_ptr()) };
        }
        Ok(bytes.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

fn initialize() -> Result<mpsc::Sender<Session>, i32> {
    // SAFETY: geteuid has no preconditions.
    if unsafe { libc::geteuid() } != 0 {
        return Err(1);
    }
    let _ = tracing_subscriber::fmt()
        .without_time()
        .with_ansi(false)
        .with_max_level(tracing::Level::WARN)
        .with_writer(|| AndroidLog)
        .try_init();
    let (ready, result) = blocking::sync_channel(1);
    std::thread::Builder::new()
        .name("Stari-Rust".into())
        .spawn(move || {
            let runtime = match tokio::runtime::Builder::new_current_thread()
                .enable_all()
                .build()
            {
                Ok(runtime) => runtime,
                Err(_) => {
                    let _ = ready.send(Err(2));
                    return;
                }
            };
            runtime.block_on(async move {
                let store = match Store::initialize("/data/adb/com.stari.monitor.rs".into()) {
                    Ok(store) => store,
                    Err(_) => {
                        let _ = ready.send(Err(3));
                        return;
                    }
                };
                let _lock = match platform::Lock::acquire(&store.0.join("daemon.lock")) {
                    Ok(lock) => lock,
                    Err(_) => {
                        let _ = ready.send(Err(4));
                        return;
                    }
                };
                let shared = Arc::new(Mutex::new(service::Service::new(store, vec![])));
                tokio::spawn(service::start_sampler(shared.clone()));
                let (sender, mut incoming) = mpsc::channel::<Session>(16);
                if ready.send(Ok(sender)).is_err() {
                    return;
                }
                let slots = Arc::new(tokio::sync::Semaphore::new(16));
                while let Some(session) = incoming.recv().await {
                    let Ok(slot) = slots.clone().try_acquire_owned() else {
                        continue;
                    };
                    if session.stream.set_nonblocking(true).is_err() {
                        continue;
                    }
                    let Ok(stream) = tokio::net::UnixStream::from_std(session.stream) else {
                        continue;
                    };
                    let (input, output) = stream.into_split();
                    let shared = shared.clone();
                    tokio::spawn(async move {
                        let _slot = slot;
                        service::connect(input, output, session.uid, session.system_ui, shared)
                            .await;
                    });
                }
            });
        })
        .map_err(|_| 2)?;
    result.recv().map_err(|_| 2)?
}

// JNI primitive-only signatures. JNIEnv and jclass are opaque and never dereferenced.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_stari_monitor_next_root_RustBackend_nativeInitialize(
    _env: *mut c_void,
    _class: *mut c_void,
) -> i32 {
    std::panic::catch_unwind(|| match BACKEND.get_or_init(initialize) {
        Ok(_) => 0,
        Err(code) => *code,
    })
    .unwrap_or(2)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_stari_monitor_next_root_RustBackend_nativeOpen(
    _env: *mut c_void,
    _class: *mut c_void,
    fd: i32,
    uid: i32,
    system_ui: u8,
) -> u8 {
    if fd < 0 {
        return 0;
    }
    // SAFETY: Java detachFd transfers exclusive ownership, on every outcome.
    let stream = unsafe { UnixStream::from_raw_fd(fd) };
    std::panic::catch_unwind(|| {
        if uid < 0 {
            return false;
        }
        BACKEND
            .get()
            .and_then(|value| value.as_ref().ok())
            .is_some_and(|sender| {
                sender
                    .try_send(Session {
                        stream,
                        uid: uid as u32,
                        system_ui: system_ui != 0,
                    })
                    .is_ok()
            })
    })
    .unwrap_or(false)
    .into()
}
