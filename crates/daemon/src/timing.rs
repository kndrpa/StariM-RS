use crate::platform;
use stari_protocol::wire::SamplingCost;
use std::{
    collections::{BTreeMap, VecDeque},
    time::Instant,
};

#[derive(Clone, Copy, Debug)]
pub(crate) struct Cost {
    pub name: &'static str,
    pub start_ms: u64,
    pub elapsed_us: u64,
    pub failed: bool,
}

pub(crate) fn timed<T>(name: &'static str, run: impl FnOnce() -> T) -> (T, Cost) {
    let start_ms = platform::boottime_ms();
    let begin = Instant::now();
    let result = run();
    (
        result,
        Cost {
            name,
            start_ms,
            elapsed_us: begin.elapsed().as_micros() as u64,
            failed: false,
        },
    )
}

#[derive(Default)]
pub(crate) struct Costs(BTreeMap<&'static str, VecDeque<Cost>>);

impl Costs {
    pub fn add(&mut self, cost: Cost) {
        let events = self.0.entry(cost.name).or_default();
        while events.len() >= 512
            || events
                .front()
                .is_some_and(|prior| cost.start_ms.saturating_sub(prior.start_ms) >= 60_000)
        {
            events.pop_front();
        }
        events.push_back(cost);
    }

    pub fn snapshot(&self, now: u64) -> Vec<SamplingCost> {
        self.0
            .iter()
            .filter_map(|(&name, events)| {
                let last = events.back()?;
                if now.saturating_sub(last.start_ms) >= 60_000 {
                    return None;
                }
                let mut summary = SamplingCost {
                    operation: name.into(),
                    last_us: last.elapsed_us,
                    last_boot_ms: last.start_ms,
                    ..Default::default()
                };
                for cost in events
                    .iter()
                    .rev()
                    .take_while(|e| now.saturating_sub(e.start_ms) < 60_000)
                {
                    summary.count += 1;
                    summary.max_us = summary.max_us.max(cost.elapsed_us);
                    summary.average_us += cost.elapsed_us;
                    summary.failures += u32::from(cost.failed);
                }
                summary.average_us /= u64::from(summary.count);
                Some(summary)
            })
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn costs_use_last_minute_only() {
        let mut costs = Costs::default();
        for start_ms in [1, 2, 4] {
            costs.add(Cost {
                name: "list",
                start_ms,
                elapsed_us: start_ms,
                failed: start_ms == 2,
            });
        }
        let s = &costs.snapshot(60_001)[0];
        assert_eq!(
            (s.count, s.failures, s.average_us, s.max_us, s.last_us),
            (2, 1, 3, 4, 4)
        );
        assert!(costs.snapshot(60_004).is_empty());
    }
}
