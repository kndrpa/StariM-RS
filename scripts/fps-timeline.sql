-- 从发现结果填入 upid 和完整图层名。从 fps-capture.json 填入开机时间窗和读数。
-- 下面是 API 37 模拟器的示例，第三个时间窗故意超出 trace。
WITH
samples(label, start_ms, end_ms, reported_fps) AS (
  VALUES ('sample 1', 74500, 75500, NULL),
         ('sample 2', 75500, 76500, NULL),
         ('incomplete', 78500, 79500, NULL)
),
target(upid, layer_name) AS (
  VALUES (1, 'TX - VRI-com.stari.monitor.rs/io.stari.monitor.next.MainActivity#100')
),
boot_clock AS (
  SELECT CASE
    WHEN min(ts - clock_value) = max(ts - clock_value) THEN min(ts - clock_value)
    WHEN count(*) = 0 AND (SELECT int_value FROM metadata WHERE name = 'trace_time_clock_id') = 6 THEN 0
  END AS offset_ns
  FROM clock_snapshot WHERE clock_name = 'BOOTTIME'
),
trace_loss AS (
  SELECT 1 FROM stats
  WHERE severity = 'data_loss' AND value > 0
  LIMIT 1
),
frame_parser AS (
  SELECT coalesce(sum(value), 0) AS parser_errors
  FROM stats WHERE name = 'frame_timeline_event_parser_errors'
),
windows AS (
  SELECT samples.*, start_ms * 1000000 + offset_ns AS start_ns,
         end_ms * 1000000 + offset_ns AS end_ns
  FROM samples CROSS JOIN boot_clock
),
display_frames AS (
  -- 以 SurfaceFlinger 的片段结束时间为呈现时间。
  SELECT display_frame_token,
         CASE WHEN min(ts + dur) = max(ts + dur) THEN min(ts + dur) END AS display_end_ns,
         min(coalesce(present_type IN ('On-time Present', 'Early Present', 'Late Present'), 0)) AS confirmed
  FROM actual_frame_timeline_slice
  WHERE surface_frame_token IS NULL AND layer_name IS NULL
    AND display_frame_token > 0 AND dur > 0
  GROUP BY display_frame_token
),
target_frames AS (
  SELECT frame.surface_frame_token, display.display_end_ns,
         coalesce(display.display_end_ns, frame.ts + max(frame.dur, 0)) AS event_ns,
         CASE
           WHEN frame.present_type = 'Dropped Frame' THEN 'dropped'
           WHEN frame.dur > 0 AND display.display_end_ns IS NOT NULL AND display.confirmed
             AND frame.present_type IN ('On-time Present', 'Early Present', 'Late Present') THEN 'presented'
           ELSE 'unconfirmed'
         END AS status
  FROM actual_frame_timeline_slice AS frame
  JOIN target USING (upid, layer_name)
  LEFT JOIN display_frames AS display USING (display_frame_token)
  WHERE frame.surface_frame_token > 0
    AND NOT EXISTS (
      SELECT 1 FROM args
      WHERE args.arg_set_id = frame.arg_set_id AND args.key = 'Is Buffer?' AND args.display_value = 'No'
    )
),
window_counts AS (
  SELECT windows.*,
         count(DISTINCT CASE WHEN status = 'presented' THEN frames.display_end_ns END) AS presented,
         count(DISTINCT CASE WHEN status = 'dropped' THEN frames.surface_frame_token END) AS dropped,
         count(DISTINCT CASE WHEN status = 'unconfirmed' THEN frames.surface_frame_token END) AS unconfirmed
  FROM windows LEFT JOIN target_frames AS frames
    ON frames.event_ns > windows.start_ns AND frames.event_ns <= windows.end_ns
  GROUP BY label, start_ms, end_ms, reported_fps, start_ns, end_ns
),
assessed AS (
  SELECT window_counts.*, parser_errors,
         CASE
           WHEN start_ms >= end_ms THEN 'invalid_window'
           WHEN start_ns IS NULL THEN 'boottime_unverified'
           WHEN EXISTS (SELECT 1 FROM trace_loss) THEN 'trace_data_loss'
           WHEN trace_bounds.start_ts IS NULL OR trace_bounds.end_ts IS NULL THEN 'empty_trace'
           WHEN start_ns < trace_bounds.start_ts OR end_ns > trace_bounds.end_ts THEN 'outside_trace'
           WHEN NOT EXISTS (SELECT 1 FROM target_frames) THEN 'no_target_frames'
           WHEN parser_errors > 0 THEN 'frame_parser_errors'
           WHEN unconfirmed > 0 THEN 'unconfirmed_frames'
           ELSE 'comparable'
         END AS status
  FROM window_counts CROSS JOIN trace_bounds CROSS JOIN frame_parser
)
SELECT label, start_ms, end_ms, status,
       CASE WHEN status IN ('comparable', 'unconfirmed_frames', 'frame_parser_errors') THEN presented END AS confirmed_presentations,
       CASE WHEN status IN ('comparable', 'unconfirmed_frames', 'frame_parser_errors') THEN dropped END AS dropped,
       CASE WHEN status IN ('comparable', 'unconfirmed_frames', 'frame_parser_errors') THEN unconfirmed END AS unconfirmed,
       parser_errors AS trace_parser_errors,
       CASE WHEN status = 'comparable' THEN round(presented * 1000.0 / (end_ms - start_ms), 2) END AS timeline_fps,
       reported_fps,
       CASE WHEN status = 'comparable' THEN round(reported_fps - presented * 1000.0 / (end_ms - start_ms), 2) END AS delta_fps
FROM assessed ORDER BY start_ms, end_ms, label;
