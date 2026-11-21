#[allow(clippy::large_enum_variant)] // Generated protobuf oneofs; bounded frames and queues.
pub mod wire {
    include!(concat!(env!("OUT_DIR"), "/stari.v1.rs"));
}

pub const VERSION: u32 = 1;
pub const MAX_FRAME: usize = 262_144;
