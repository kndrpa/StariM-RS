//! Platform-independent configuration and synchronous Linux/Android metric readers.
//!
//! The daemon owns scheduling and calls the readers on a bounded worker. This crate
//! never starts a timer, spawns `su`, publishes telemetry, or writes configuration.

mod config;
mod readers;

pub use config::{
    default_config, export_config, import_config, metric_ids, migrate_landscape_only,
    validate_config,
};
pub use readers::Collector;
