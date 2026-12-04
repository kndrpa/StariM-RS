//! Platform-independent configuration and synchronous Linux/Android metric readers.
//!
//! The daemon owns scheduling and calls the readers on a bounded worker. This crate
//! never starts a timer, spawns `su`, publishes telemetry, or writes configuration.

mod config;
mod readers;

pub use config::{
    CONFIG_SCHEMA_VERSION, DEFAULT_INTERVAL_MS, add_battery_level, default_config, export_config,
    import_config, metric_ids, validate_config, validate_display_profile,
};
pub use readers::{Collector, ReaderGroup, boottime_ms, write_diagnostic_nodes};
