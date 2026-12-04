use super::{FPSGO_PATHS, PANEL_FPS_PATHS, battery_supplies, boottime_ms, gpu, panel_node_paths};
use std::{
    collections::{BTreeSet, HashSet},
    fs::{self, File},
    io::{self, Read, Write},
    path::{Path, PathBuf},
    sync::{LazyLock, mpsc},
    time::Duration,
};

const NODE_LIMIT: usize = 4 * 1024;
const NODE_BUDGET: usize = 240 * 1024;
const READ_LIMIT_MS: u64 = 500;

type KernelJob = Box<dyn FnOnce() + Send>;

// A blocked kernel read can occupy this worker, but it cannot block export or
// cause the next request to create another worker.
static KERNEL_READER: LazyLock<io::Result<mpsc::SyncSender<KernelJob>>> = LazyLock::new(|| {
    let (sender, receiver) = mpsc::sync_channel::<KernelJob>(1);
    std::thread::Builder::new()
        .name("Stari-RootNodes".into())
        .spawn(move || {
            for read in receiver {
                read();
            }
        })?;
    Ok(sender)
});

/// Collect raw evidence from fixed kernel directories with the diagnostics limits.
pub fn write_diagnostic_nodes(output: impl Write, deadline_ms: u64) -> io::Result<()> {
    Evidence::new(PathBuf::from("/"), output, deadline_ms).collect()
}

struct Evidence<W> {
    root: PathBuf,
    output: W,
    deadline_ms: u64,
    node_bytes: usize,
    reader_unavailable: bool,
}

impl<W: Write> Evidence<W> {
    fn new(root: PathBuf, output: W, deadline_ms: u64) -> Self {
        Self {
            root,
            output,
            deadline_ms,
            node_bytes: 0,
            reader_unavailable: false,
        }
    }

    fn collect(mut self) -> io::Result<()> {
        self.nodes(
            "Root environment",
            [
                "/proc/self/attr/current",
                "/sys/fs/selinux/enforce",
                "/proc/version",
            ],
        )?;
        self.nodes("FPSGO", FPSGO_PATHS.iter().copied())?;

        let mut panel = strings(PANEL_FPS_PATHS);
        for entry in self.directories("/sys/class/drm", 24, |name| name.starts_with("card"))? {
            let devices = self.directories(&format!("{entry}/device"), 16, |name| {
                name.contains("crtc") || name.contains("DSI")
            })?;
            for device in std::iter::once(entry).chain(devices) {
                panel.extend(panel_node_paths(&device));
            }
        }
        self.nodes("Panel FPS", unique(&panel))?;

        let mut gpu = strings(gpu::GPU_DIAGNOSTIC_PATHS);
        for entry in self.directories("/sys/class/devfreq", 16, |name| {
            let lower = name.to_ascii_lowercase();
            ["gpu", "mali", "kgsl"]
                .iter()
                .any(|needle| lower.contains(needle))
        })? {
            gpu.extend(
                ["cur_freq", "load", "utilization", "gpu_loading"]
                    .map(|field| format!("{entry}/{field}")),
            );
        }
        self.nodes("GPU", unique(&gpu))?;

        let cpus = self.directories("/sys/devices/system/cpu", 32, |name| numbered(name, "cpu"))?;
        let cpu_paths: Vec<_> = cpus
            .into_iter()
            .map(|entry| format!("{entry}/cpufreq/scaling_cur_freq"))
            .collect();
        self.nodes(
            "CPU",
            std::iter::once("/proc/stat").chain(cpu_paths.iter().map(String::as_str)),
        )?;
        self.nodes("Memory and network", ["/proc/meminfo", "/proc/net/dev"])?;

        let zones = self.directories("/sys/class/thermal", 24, |name| {
            numbered(name, "thermal_zone")
        })?;
        let temperatures: Vec<_> = zones
            .into_iter()
            .flat_map(|entry| [format!("{entry}/type"), format!("{entry}/temp")])
            .collect();
        self.nodes("Thermal zones", temperatures.iter().map(String::as_str))?;
        self.batteries()
    }

    fn batteries(&mut self) -> io::Result<()> {
        let canonical = [
            "/sys/class/power_supply/battery",
            "/sys/class/power_supply/bms",
        ];
        let paths = battery_paths(canonical);
        self.nodes("Battery", paths.iter().map(String::as_str))?;
        if self.stop_reason().is_none() {
            let root = self.root.clone();
            match self.read(move |_| Ok(battery_supplies(&root))) {
                Ok(supplies) => {
                    let additional = battery_paths(
                        supplies
                            .iter()
                            .map(String::as_str)
                            .filter(|supply| !canonical.contains(supply)),
                    );
                    if !additional.is_empty() {
                        self.nodes(
                            "Additional battery supplies",
                            additional.iter().map(String::as_str),
                        )?;
                    }
                }
                Err(error) => writeln!(self.output, "\nbattery_discovery_error {error}")?,
            }
        }
        self.output.flush()
    }

    fn nodes<'a>(
        &mut self,
        group: &str,
        paths: impl IntoIterator<Item = &'a str>,
    ) -> io::Result<()> {
        writeln!(self.output, "\n=== {group} ===")?;
        self.output.flush()?;
        let mut missing = Vec::new();
        let (mut readable, mut failed, mut truncated, mut skipped) = (0, 0, 0, 0);
        for path in paths {
            if self.stop_reason().is_some() {
                skipped += 1;
                continue;
            }
            let file = self.resolve(path);
            let limit = NODE_LIMIT.min(NODE_BUDGET - self.node_bytes);
            match self.read(move |_| {
                let mut data = Vec::new();
                File::open(file)?
                    .take((limit + 1) as u64)
                    .read_to_end(&mut data)?;
                Ok(data)
            }) {
                Ok(data) => {
                    let accepted = data.len().min(limit);
                    self.node_bytes += accepted;
                    let value = String::from_utf8_lossy(&data[..accepted]);
                    writeln!(self.output, "-- {path} --")?;
                    write!(self.output, "{value}")?;
                    if data.len() > accepted {
                        writeln!(self.output, "\n[node truncated]")?;
                        truncated += 1;
                    } else {
                        writeln!(self.output)?;
                    }
                    readable += 1;
                    self.output.flush()?;
                }
                Err(error) if error.kind() == io::ErrorKind::NotFound => missing.push(path),
                Err(error) => {
                    if error.kind() == io::ErrorKind::PermissionDenied {
                        writeln!(self.output, "denied {path}")?;
                    } else {
                        writeln!(self.output, "read_error {path} {error}")?;
                    }
                    failed += 1;
                }
            }
        }
        if !missing.is_empty() {
            writeln!(self.output, "missing candidates ({})", missing.len())?;
            for path in &missing {
                writeln!(self.output, "  {path}")?;
            }
        }
        let status = if skipped + truncated + failed > 0 {
            "partial"
        } else if readable > 0 {
            "ok"
        } else {
            "unavailable"
        };
        let missing = missing.len();
        writeln!(
            self.output,
            "status={status} readable={readable} missing={missing} failed={failed} truncated={truncated} skipped={skipped}"
        )?;
        if skipped > 0
            && let Some(reason) = self.stop_reason()
        {
            writeln!(self.output, "limit={reason}")?;
        }
        self.output.flush()
    }

    fn directories(
        &mut self,
        path: &str,
        limit: usize,
        accepts: impl Fn(&str) -> bool + Send + 'static,
    ) -> io::Result<Vec<String>> {
        if self.reader_unavailable || boottime_ms() >= self.deadline_ms {
            return Ok(Vec::new());
        }
        let directory = self.resolve(path);
        match self.read(move |deadline| {
            let mut entries = BTreeSet::new();
            let mut truncated = false;
            for entry in fs::read_dir(directory)? {
                if boottime_ms() >= deadline {
                    return Err(io::ErrorKind::TimedOut.into());
                }
                let name = entry?.file_name();
                if let Some(name) = name.to_str().filter(|name| accepts(name)) {
                    entries.insert(name.to_owned());
                    if entries.len() > limit {
                        entries.pop_last();
                        truncated = true;
                    }
                }
            }
            Ok((entries, truncated))
        }) {
            Ok((entries, truncated)) => {
                if truncated {
                    writeln!(self.output, "\ndirectory_truncated {path}")?;
                }
                Ok(entries
                    .into_iter()
                    .map(|entry| format!("{path}/{entry}"))
                    .collect())
            }
            Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(Vec::new()),
            Err(error) => {
                writeln!(self.output, "\ndirectory_error {path} {error}")?;
                Ok(Vec::new())
            }
        }
    }

    fn read<T: Send + 'static>(
        &mut self,
        read: impl FnOnce(u64) -> io::Result<T> + Send + 'static,
    ) -> io::Result<T> {
        let deadline = self.deadline_ms.min(boottime_ms() + READ_LIMIT_MS);
        let (send, result) = mpsc::sync_channel(1);
        let job = Box::new(move || {
            if boottime_ms() < deadline {
                let _ = send.send(read(deadline));
            }
        });
        if !KERNEL_READER
            .as_ref()
            .is_ok_and(|reader| reader.try_send(job).is_ok())
        {
            self.reader_unavailable = true;
            return Err(io::Error::other("Node worker busy"));
        }
        match result.recv_timeout(Duration::from_millis(
            deadline.saturating_sub(boottime_ms()),
        )) {
            Ok(result) => {
                self.reader_unavailable = result
                    .as_ref()
                    .is_err_and(|error| error.kind() == io::ErrorKind::TimedOut);
                result
            }
            Err(_) => {
                self.reader_unavailable = true;
                Err(io::Error::new(
                    io::ErrorKind::TimedOut,
                    "Kernel read timed out",
                ))
            }
        }
    }

    fn resolve(&self, path: &str) -> PathBuf {
        if self.root == Path::new("/") {
            PathBuf::from(path)
        } else {
            self.root.join(path.trim_start_matches('/'))
        }
    }

    fn stop_reason(&self) -> Option<&'static str> {
        if self.reader_unavailable {
            Some("node_reader_unavailable")
        } else if boottime_ms() >= self.deadline_ms {
            Some("deadline")
        } else if self.node_bytes >= NODE_BUDGET {
            Some("node_budget")
        } else {
            None
        }
    }
}

fn strings(paths: &[&str]) -> Vec<String> {
    paths.iter().map(|&path| path.to_owned()).collect()
}

fn unique(paths: &[String]) -> impl Iterator<Item = &str> {
    let mut seen = HashSet::new();
    paths
        .iter()
        .map(String::as_str)
        .filter(move |&path| seen.insert(path))
}

fn numbered(name: &str, prefix: &str) -> bool {
    name.strip_prefix(prefix).is_some_and(|suffix| {
        !suffix.is_empty() && suffix.bytes().all(|byte| byte.is_ascii_digit())
    })
}

fn battery_paths<'a>(supplies: impl IntoIterator<Item = &'a str>) -> Vec<String> {
    supplies
        .into_iter()
        .flat_map(|supply| {
            // A slow current node should not hide status, temperature or voltage.
            ["status", "temp", "voltage_now", "current_now", "capacity"]
                .into_iter()
                .map(move |field| format!("{supply}/{field}"))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_diagnostic_only_nodes_order_and_limits() -> io::Result<()> {
        let root = std::env::temp_dir().join(format!("stari-diagnostic-{}", std::process::id()));
        let put = |path: &str, text: &str| -> io::Result<()> {
            let file = root.join(path);
            fs::create_dir_all(file.parent().unwrap())?;
            fs::write(file, text)
        };
        put(
            "sys/class/drm/card1/device/DSI-1/panel/measured_fps",
            "59.8\n",
        )?;
        put("sys/class/devfreq/gpubw/gpu_loading", "diagnostic only\n")?;
        put("sys/class/thermal/thermal_zone11/type", "skin\n")?;
        put("sys/class/thermal/thermal_zone2/type", "soc\n")?;
        put("sys/class/power_supply/battery/status", "Discharging\n")?;
        put("sys/class/power_supply/battery/temp", "240\n")?;
        put("sys/class/power_supply/battery/voltage_now", "4000000\n")?;
        put("sys/class/power_supply/battery/current_now", "-150000\n")?;
        put("sys/class/power_supply/battery/capacity", "50\n")?;
        put("sys/class/power_supply/bms/current_now", "-145000\n")?;
        put("sys/class/power_supply/internal/type", "Battery\n")?;
        put("sys/class/power_supply/internal/current_now", "-4321\n")?;
        put("proc/version", &"x".repeat(NODE_LIMIT + 1))?;
        let mut output = Vec::new();
        let result = Evidence::new(root.clone(), &mut output, boottime_ms() + 13_500).collect();
        fs::remove_dir_all(root)?;
        result?;
        let output = String::from_utf8(output).unwrap();
        assert!(output.contains(&format!("{}\n[node truncated]", "x".repeat(NODE_LIMIT))));
        assert!(output.contains("DSI-1/panel/measured_fps --\n59.8"));
        assert!(output.contains("gpubw/gpu_loading --\ndiagnostic only"));
        assert!(
            output.find("thermal_zone11/type").unwrap()
                < output.find("thermal_zone2/type").unwrap()
        );
        assert!(output.contains("internal/current_now --\n-4321"));
        let battery_nodes = [
            "battery/status",
            "battery/temp",
            "battery/voltage_now",
            "battery/current_now",
            "battery/capacity",
            "bms/current_now",
        ];
        assert!(
            battery_nodes
                .windows(2)
                .all(|pair| { output.find(pair[0]).unwrap() < output.find(pair[1]).unwrap() })
        );
        assert!(output.contains("missing candidates"));
        Ok(())
    }
}
