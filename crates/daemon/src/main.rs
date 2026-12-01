use stari_backend::{platform, service, storage};
use std::{io, path::PathBuf, sync::Arc};
use tokio::sync::Mutex;

#[tokio::main(flavor = "current_thread")]
async fn main() -> io::Result<()> {
    tracing_subscriber::fmt()
        .with_writer(std::io::stderr)
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "stari_daemon=info".into()),
        )
        .init();
    let mut args = std::env::args().skip(1);
    let mut data = None;
    let mut stdio = false;
    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--write-preview-state" => {
                use prost::Message;
                use stari_protocol::wire::{Response, State, response};

                let path = args.next().ok_or_else(|| {
                    io::Error::other("--write-preview-state requires an output file")
                })?;
                let response = Response {
                    id: 1,
                    body: Some(response::Body::State(State {
                        protocol_version: stari_protocol::VERSION,
                        session_id: "preview".into(),
                        config: Some(stari_core::default_config()),
                        ..Default::default()
                    })),
                };
                return std::fs::write(path, response.encode_to_vec());
            }
            "--version" => {
                println!(
                    "stari-daemon {} protocol {}",
                    env!("CARGO_PKG_VERSION"),
                    stari_protocol::VERSION
                );
                return Ok(());
            }
            "--stdio" => stdio = true,
            "--data-dir" => {
                data =
                    Some(PathBuf::from(args.next().ok_or_else(|| {
                        io::Error::other("--data-dir requires a path")
                    })?))
            }
            "--diagnose" => {
                for cap in stari_core::Collector::new().capabilities() {
                    println!(
                        "{}\t{}\t{}\t{}",
                        cap.metric_id, cap.available, cap.source, cap.detail
                    );
                }
                return Ok(());
            }
            _ => return Err(io::Error::other(format!("unknown argument: {arg}"))),
        }
    }
    #[cfg(target_os = "android")]
    {
        return Err(io::Error::other(
            "Android sessions are hosted by the APK RootService Binder FD",
        ));
    }
    #[cfg(not(target_os = "android"))]
    {
        if !stdio {
            return Err(io::Error::other(
                "desktop transport requires --stdio; Android uses the RootService Binder FD",
            ));
        }
        let data = data.ok_or_else(|| io::Error::other("--data-dir is required with --stdio"))?;
        let store = storage::Store::initialize(data)?;
        let _lock = platform::Lock::acquire(&store.0.join("daemon.lock"))?;
        let service = Arc::new(Mutex::new(service::Service::new(store, vec![])));
        tokio::spawn(service::start_sampler(service.clone()));
        service::connect(tokio::io::stdin(), tokio::io::stdout(), 0, false, service).await;
        Ok(())
    }
}
