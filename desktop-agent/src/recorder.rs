use chrono::{DateTime, Utc};
use serde::Serialize;
use std::time::Instant;
use uuid::Uuid;

use crate::platform::Observation;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Event {
    pub id: Uuid,
    kind: &'static str,
    target_type: &'static str,
    target: String,
    started_at: DateTime<Utc>,
    ended_at: DateTime<Utc>,
}

struct Span {
    observation: Observation,
    start: DateTime<Utc>,
    confirmed: DateTime<Utc>,
    last_sample: Instant,
}

#[derive(Default)]
pub struct Recorder(Option<Span>);

impl Recorder {
    pub fn sample(
        &mut self,
        observation: Observation,
        now: DateTime<Utc>,
        tick: Instant,
    ) -> Option<Event> {
        let old = self.0.take();
        if let Some(mut span) = old {
            let elapsed = tick.saturating_duration_since(span.last_sample);
            let wall = (now - span.confirmed).num_milliseconds();
            let contiguous = elapsed.as_millis() <= 4_000
                && wall > 0
                && (wall - elapsed.as_millis() as i64).abs() <= 2_000;
            if contiguous && span.observation == observation {
                span.confirmed = now;
                span.last_sample = tick;
                if (now - span.start).num_seconds() < 60 {
                    self.0 = Some(span);
                    return None;
                }
            }
            self.begin(observation, now, tick);
            return span.event();
        }
        self.begin(observation, now, tick);
        None
    }

    fn begin(&mut self, observation: Observation, now: DateTime<Utc>, tick: Instant) {
        if !matches!(observation, Observation::Unavailable(_)) {
            self.0 = Some(Span {
                observation,
                start: now,
                confirmed: now,
                last_sample: tick,
            });
        }
    }

    pub fn finish(&mut self) -> Option<Event> {
        self.0.take().and_then(Span::event)
    }
}

impl Span {
    fn event(self) -> Option<Event> {
        if (self.confirmed - self.start).num_milliseconds() < 1 {
            return None;
        }
        let (kind, target_type, target) = match self.observation {
            Observation::App(target) => ("USAGE", "APP", target),
            Observation::Idle => ("STATE", "DEVICE", "idle".into()),
            Observation::Unavailable(_) => return None,
        };
        Some(Event {
            id: Uuid::new_v4(),
            kind,
            target_type,
            target,
            started_at: self.start,
            ended_at: self.confirmed,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    #[test]
    fn sleep_gap_is_not_attributed_to_the_previous_app() {
        let mut recorder = Recorder::default();
        let now = Utc::now();
        let instant = Instant::now();
        let app = Observation::App("macos.bundle.com.test".into());
        assert!(recorder.sample(app.clone(), now, instant).is_none());
        assert!(
            recorder
                .sample(
                    app.clone(),
                    now + chrono::Duration::seconds(1),
                    instant + Duration::from_secs(1)
                )
                .is_none()
        );
        let event = recorder
            .sample(
                app,
                now + chrono::Duration::seconds(100),
                instant + Duration::from_secs(100),
            )
            .unwrap();
        assert_eq!(event.ended_at, now + chrono::Duration::seconds(1));
        assert!(recorder.finish().is_none());
    }
}
