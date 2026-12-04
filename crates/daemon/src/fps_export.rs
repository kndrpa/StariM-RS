use serde_json::{Value, json};
use stari_protocol::wire::{ForegroundTask, FpsCapture, FpsCapturePoint, Quality, Sample};
use std::{
    collections::HashSet,
    io::{self, Write},
    sync::Arc,
};

const COMPLETE: &str = "=== FPS capture complete ===";

pub(crate) fn write(
    capture: &FpsCapture,
    points: &[Arc<FpsCapturePoint>],
    mut output: impl Write,
) -> io::Result<()> {
    writeln!(
        output,
        "@{}",
        json!({
            "count": points.len(), "active": capture.active, "skipped": capture.skipped_points,
        })
    )?;
    writeln!(
        output,
        "{{\"started_boottime_ms\":{},\"deadline_boottime_ms\":{},\"stopped_boottime_ms\":{},\"active\":{},\"skipped_points\":{},\"points\":[",
        capture.started_boottime_ms,
        capture.deadline_boottime_ms,
        capture.stopped_boottime_ms,
        capture.active,
        capture.skipped_points,
    )?;
    for (index, point) in points.iter().enumerate() {
        if index > 0 {
            output.write_all(b",")?;
        }
        serde_json::to_writer(&mut output, &point_json(point))?;
        output.write_all(b"\n")?;
    }
    writeln!(output, "]}}")?;
    for segment in points.chunk_by(|a, b| {
        a.foreground_generation == b.foreground_generation
            && same_task(&a.foreground, &b.foreground)
    }) {
        writeln!(
            output,
            "@{}",
            segment_summary(capture.started_boottime_ms, segment)
        )?;
    }
    writeln!(output, "{COMPLETE}")?;
    output.flush()
}

fn same_task(a: &Option<ForegroundTask>, b: &Option<ForegroundTask>) -> bool {
    match (a, b) {
        (Some(a), Some(b)) => {
            a.task_id == b.task_id
                && a.package_name == b.package_name
                && a.activity == b.activity
                && a.display_id == b.display_id
                && a.transition_generation == b.transition_generation
        }
        (None, None) => true,
        _ => false,
    }
}

#[derive(Default)]
struct Stats<'a> {
    valid: usize,
    seen: HashSet<(u64, &'a str)>,
    values: Vec<f64>,
}

fn include<'a>(
    groups: &mut Vec<((bool, &'static str), Stats<'a>)>,
    key: (bool, &'static str),
    sample: &'a Sample,
) {
    let index = groups
        .iter()
        .position(|(group, _)| *group == key)
        .unwrap_or_else(|| {
            groups.push((key, Stats::default()));
            groups.len() - 1
        });
    let stats = &mut groups[index].1;
    if sample.quality == Quality::Valid as i32 && sample.value.is_finite() {
        stats.valid += 1;
        if stats
            .seen
            .insert((sample.boottime_ms, sample.source.as_str()))
        {
            stats.values.push(sample.value);
        }
    }
}

fn segment_summary(started: u64, points: &[Arc<FpsCapturePoint>]) -> Value {
    let first = &points[0];
    let last = &points[points.len() - 1];
    let mut groups = Vec::new();
    for point in points {
        for candidate in &point.candidates {
            if let Some(sample) = &candidate.sample {
                let group = match candidate.mode.as_str() {
                    "task" => "task",
                    "timestats" => "timestats",
                    "fpsgo" => "fpsgo",
                    "panel_root" => "panel_root",
                    "panel_systemui" => "panel_systemui",
                    _ => "unknown",
                };
                include(&mut groups, (false, group), sample);
            }
        }
        if let Some(sample) = &point.displayed {
            let group = match sample.source.split(':').next().unwrap_or("") {
                "framework.task" => "task",
                "surfaceflinger.timestats" | "surfaceflinger.latency" => "timestats",
                "mtk.fpsgo" => "fpsgo",
                "panel" => "panel",
                _ => "unknown",
            };
            include(&mut groups, (true, group), sample);
        }
    }
    let rows: Vec<_> = groups
        .into_iter()
        .map(|((displayed, source), mut stats)| {
            stats.values.sort_unstable_by(f64::total_cmp);
            let count = stats.values.len();
            let median = (count > 0)
                .then(|| stats.values[(count - 1) / 2].midpoint(stats.values[count / 2]));
            json!({
                "displayed": displayed, "source": source, "valid": stats.valid,
                "distinct": count, "median": median,
            })
        })
        .collect();
    json!({
        "from_ms": first.boottime_ms.saturating_sub(started),
        "to_ms": last.boottime_ms.saturating_sub(started),
        "count": points.len(),
        "foreground": first.foreground.as_ref().map(|task| json!({
            "package": task.package_name, "activity": task.activity, "task": task.task_id,
        })),
        "rows": rows,
    })
}

fn point_json(point: &FpsCapturePoint) -> Value {
    let mut value = json!({
        "boottime_ms": point.boottime_ms, "mode": mode(&point.mode),
        "monitor_requested": point.monitor_requested, "host_attached": point.host_attached,
        "host_mode": match point.host_mode.as_str() {
            "status_bar" | "overlay" | "none" => &point.host_mode,
            _ => "unknown",
        },
        "host_local_fps_requested": point.host_local_fps_requested,
        "host_boottime_ms": point.host_boottime_ms,
        "selection_reason": point.selection_reason,
        "candidates": point.candidates.iter().map(|candidate| {
            let mut value = json!({"mode": mode(&candidate.mode)});
            if let Some(sample) = &candidate.sample {
                value["sample"] = sample_json(sample);
            }
            value
        }).collect::<Vec<_>>(),
    });
    if point.foreground_generation != 0 {
        value["foreground_generation"] = json!(point.foreground_generation);
    }
    if let Some(landscape) = point.landscape {
        value["landscape"] = json!(landscape);
    }
    if let Some(task) = &point.foreground {
        let mut task_json = json!({
            "boottime_ms": task.boottime_ms, "task_id": task.task_id,
            "package": task.package_name, "activity": task.activity,
        });
        if let Some(id) = task.display_id {
            task_json["display_id"] = json!(id);
        }
        if task.transition_generation != 0 {
            task_json["transition_generation"] = json!(task.transition_generation);
        }
        value["foreground"] = task_json;
    }
    if let Some(sample) = &point.selected {
        value["selected"] = sample_json(sample);
    }
    if let Some(sample) = &point.displayed {
        value["displayed"] = sample_json(sample);
    }
    value
}

fn sample_json(sample: &Sample) -> Value {
    let quality = Quality::try_from(sample.quality).ok();
    let mut value = json!({
        "boottime_ms": sample.boottime_ms,
        "quality": quality.map_or("UNRECOGNIZED", |quality| quality.as_str_name()),
        "source": sample.source,
        "value": matches!(quality, Some(Quality::Valid | Quality::Stale)).then_some(sample.value),
        "detail": sample.detail, "text": sample.text,
    });
    if let Some(evidence) = &sample.fps_evidence {
        let mut result = json!({
            "window_start_boottime_ms": evidence.window_start_boottime_ms,
            "window_end_boottime_ms": evidence.window_end_boottime_ms,
            "observed_id": evidence.observed_id, "raw": evidence.raw,
        });
        for (key, field) in [
            ("frame_count", evidence.frame_count),
            ("counter_before", evidence.counter_before),
            ("counter_after", evidence.counter_after),
        ] {
            if let Some(value) = field {
                result[key] = json!(value);
            }
        }
        value["evidence"] = result;
    }
    value
}

fn mode(value: &str) -> &str {
    match value {
        "" => "auto",
        "auto" | "task" | "timestats" | "fpsgo" | "panel" | "panel_root" | "panel_systemui" => {
            value
        }
        _ => "unknown",
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use stari_protocol::wire::{FpsCandidate, FpsEvidence};

    #[test]
    fn exports_raw_evidence_and_summarizes_distinct_valid_samples_by_foreground() {
        let task = ForegroundTask {
            task_id: 7,
            package_name: "com.example.game".into(),
            activity: "com.example.game/.Main".into(),
            display_id: Some(0),
            ..Default::default()
        };
        let fps = Sample {
            boottime_ms: 10_000,
            value: 60.0,
            source: "framework.task:7".into(),
            quality: Quality::Valid as i32,
            fps_evidence: Some(FpsEvidence {
                counter_before: Some(0),
                raw: "evidence\nline".into(),
                ..Default::default()
            }),
            ..Default::default()
        };
        let point = |stamp, task, sample: Sample| {
            Arc::new(FpsCapturePoint {
                boottime_ms: stamp,
                foreground: Some(task),
                candidates: vec![FpsCandidate {
                    mode: "task".into(),
                    sample: Some(sample),
                }],
                ..Default::default()
            })
        };
        let points = [
            point(10_000, task.clone(), fps.clone()),
            point(11_000, task.clone(), fps.clone()),
            point(
                12_000,
                task.clone(),
                Sample {
                    boottime_ms: 12_000,
                    value: 0.0,
                    ..fps.clone()
                },
            ),
            point(
                13_000,
                ForegroundTask {
                    activity: ".Settings".into(),
                    ..task
                },
                Sample {
                    quality: Quality::WarmingUp as i32,
                    ..fps
                },
            ),
        ];
        let capture = FpsCapture {
            started_boottime_ms: 10_000,
            active: true,
            ..Default::default()
        };
        let mut output = Vec::new();
        write(&capture, &points, &mut output).unwrap();
        let text = String::from_utf8(output).unwrap();
        let summaries: Vec<Value> = text
            .lines()
            .filter_map(|line| line.strip_prefix('@'))
            .map(|line| serde_json::from_str(line).unwrap())
            .collect();
        assert_eq!(
            summaries[0],
            json!({"count": 4, "active": true, "skipped": 0})
        );
        assert_eq!(
            summaries[1]["rows"][0],
            json!({
                "displayed": false, "source": "task", "valid": 3, "distinct": 2, "median": 30.0,
            })
        );
        assert_eq!(summaries[2]["foreground"]["activity"], ".Settings");
        assert!(summaries[2]["rows"][0]["median"].is_null());
        let raw = text
            .lines()
            .filter(|line| !line.starts_with('@') && *line != COMPLETE)
            .collect::<Vec<_>>()
            .join("\n");
        let raw: Value = serde_json::from_str(&raw).unwrap();
        assert_eq!(raw["points"].as_array().unwrap().len(), 4);
        let first = &raw["points"][0];
        assert_eq!(first["foreground"]["display_id"], 0);
        assert!(first.get("landscape").is_none());
        let evidence = &first["candidates"][0]["sample"]["evidence"];
        assert_eq!(evidence["counter_before"], 0);
        assert_eq!(evidence["raw"], "evidence\nline");
        assert!(raw["points"][3]["candidates"][0]["sample"]["value"].is_null());
        assert_eq!(text.lines().last(), Some(COMPLETE));
    }
}
