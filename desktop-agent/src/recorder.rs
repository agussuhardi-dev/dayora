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
    #[serde(skip_serializing_if = "Option::is_none")]
    application: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    app_name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    page_title: Option<String>,
    #[cfg(target_os = "macos")]
    #[serde(skip)]
    bundle_id: Option<String>,
    started_at: DateTime<Utc>,
    ended_at: DateTime<Utc>,
}

#[cfg(target_os = "macos")]
impl Event {
    pub fn icon_identity(&self) -> Option<(&str, &str)> {
        Some((
            self.application.as_deref().unwrap_or(&self.target),
            self.bundle_id.as_deref()?,
        ))
    }
}

struct Span {
    observation: Observation,
    start: DateTime<Utc>,
    confirmed: DateTime<Utc>,
    last_sample: Instant,
}

#[derive(Default)]
pub struct Recorder {
    span: Option<Span>,
}

impl Recorder {
    pub fn sample(
        &mut self,
        observation: Observation,
        now: DateTime<Utc>,
        tick: Instant,
    ) -> Option<Event> {
        let skip = matches!(observation, Observation::Idle | Observation::Unavailable(_));
        if let Some(mut span) = self.span.take() {
            let elapsed = tick.saturating_duration_since(span.last_sample);
            let wall = (now - span.confirmed).num_milliseconds();
            let contiguous = elapsed.as_millis() <= 3_000
                && wall > 0
                && (wall - elapsed.as_millis() as i64).abs() <= 2_000;
            if contiguous && matches!(observation, Observation::Unavailable(_)) {
                // A transient Accessibility/NSWorkspace miss should not split an otherwise
                // continuous foreground interval. Do not advance confirmation while unavailable.
                self.span = Some(span);
                return None;
            }
            if contiguous {
                span.confirmed = now;
                span.last_sample = tick;
                if !skip && span.observation == observation && (now - span.start).num_seconds() < 10
                {
                    self.span = Some(span);
                    return None;
                }
            }
            if !skip {
                self.begin(observation, now, tick);
            }
            return span.event();
        }
        if !skip {
            self.begin(observation, now, tick);
        }
        None
    }

    fn begin(&mut self, observation: Observation, now: DateTime<Utc>, tick: Instant) {
        self.span = Some(Span {
            observation,
            start: now,
            confirmed: now,
            last_sample: tick,
        });
    }

    pub fn finish(&mut self) -> Option<Event> {
        self.span.take().and_then(Span::event)
    }
}

impl Span {
    fn event(self) -> Option<Event> {
        if (self.confirmed - self.start).num_milliseconds() < 1 {
            return None;
        }
        let (target_type, target, application, app, page_title) = match self.observation {
            Observation::App(app) => {
                #[cfg(any(target_os = "macos", test))]
                let title = app.window_title.clone();
                #[cfg(not(any(target_os = "macos", test)))]
                let title = None;
                ("APP", app.target.clone(), None, app, title)
            }
            #[cfg(any(target_os = "macos", test))]
            Observation::Site { app, domain, title } => {
                ("DOMAIN", domain, Some(app.target.clone()), app, title)
            }
            Observation::Idle | Observation::Unavailable(_) => return None,
        };
        Some(Event {
            id: Uuid::new_v4(),
            kind: "USAGE",
            target_type,
            target,
            application,
            app_name: app.name,
            page_title,
            #[cfg(target_os = "macos")]
            bundle_id: app.bundle_id,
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
    fn switching_preview_documents_keeps_the_app_identity() {
        let mut recorder = Recorder::default();
        let now = Utc::now();
        let tick = Instant::now();
        let mut app = crate::platform::App::new("macos.bundle.sha256.preview".into());
        app.name = Some("Preview".into());
        app.window_title = Some("First.pdf".into());
        recorder.sample(Observation::App(app.clone()), now, tick);
        app.window_title = Some("Second.pdf".into());
        let next = Observation::App(app);
        let first = recorder
            .sample(
                next.clone(),
                now + chrono::Duration::seconds(1),
                tick + Duration::from_secs(1),
            )
            .unwrap();
        recorder.sample(
            next,
            now + chrono::Duration::seconds(2),
            tick + Duration::from_secs(2),
        );
        let second = recorder.finish().unwrap();
        assert_eq!(first.target, second.target);
        assert_eq!(first.target_type, "APP");
        assert_eq!(first.app_name.as_deref(), Some("Preview"));
        assert_eq!(first.page_title.as_deref(), Some("First.pdf"));
        assert_eq!(second.page_title.as_deref(), Some("Second.pdf"));
    }

    #[test]
    fn a_browser_switch_to_a_domain_records_a_distinct_interval() {
        let mut recorder = Recorder::default();
        let now = Utc::now();
        let tick = Instant::now();
        let mut app = crate::platform::App::new("macos.bundle.id.com.google.chrome".into());
        app.name = Some("Google Chrome".into());
        let browser = Observation::App(app.clone());
        let site = Observation::Site {
            app,
            domain: "example.com".into(),
            title: Some("Example article".into()),
        };
        let second = chrono::Duration::seconds(1);
        recorder.sample(browser.clone(), now, tick);
        recorder.sample(browser, now + second, tick + Duration::from_secs(1));
        let app_event = recorder
            .sample(
                site.clone(),
                now + second * 2,
                tick + Duration::from_secs(2),
            )
            .unwrap();
        recorder.sample(site, now + second * 3, tick + Duration::from_secs(3));
        let site_event = recorder.finish().unwrap();
        assert_eq!(app_event.target_type, "APP");
        assert!(app_event.ended_at <= site_event.started_at);
        assert_eq!(site_event.target_type, "DOMAIN");
        assert_eq!(site_event.target, "example.com");
        assert_eq!(
            site_event.application.as_deref(),
            Some("macos.bundle.id.com.google.chrome")
        );
        assert_eq!(site_event.app_name.as_deref(), Some("Google Chrome"));
        assert_eq!(site_event.page_title.as_deref(), Some("Example article"));
    }

    #[test]
    fn idle_ends_usage_without_recording_device_status() {
        let mut recorder = Recorder::default();
        let now = Utc::now();
        let tick = Instant::now();
        let app = Observation::App(crate::platform::App::new("editor".into()));
        let second = chrono::Duration::seconds(1);
        recorder.sample(app.clone(), now, tick);
        recorder.sample(app.clone(), now + second, tick + Duration::from_secs(1));
        let event = recorder
            .sample(
                Observation::Idle,
                now + second * 2,
                tick + Duration::from_secs(2),
            )
            .unwrap();
        assert_eq!(event.ended_at, now + second * 2);
        assert!(
            recorder
                .sample(
                    Observation::Idle,
                    now + second * 3,
                    tick + Duration::from_secs(3)
                )
                .is_none()
        );
        assert!(
            recorder
                .sample(app, now + second * 4, tick + Duration::from_secs(4))
                .is_none()
        );
        assert!(recorder.finish().is_none());
    }

    #[test]
    fn sleep_gap_is_not_attributed_to_the_previous_app() {
        let mut recorder = Recorder::default();
        let now = Utc::now();
        let instant = Instant::now();
        let app = Observation::App(crate::platform::App::new("macos.bundle.com.test".into()));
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

    #[test]
    fn transient_unavailable_sample_does_not_split_the_same_app() {
        let mut recorder = Recorder::default();
        let now = Utc::now();
        let tick = Instant::now();
        let app = Observation::App(crate::platform::App::new("macos.bundle.com.test".into()));
        let second = chrono::Duration::seconds(1);
        recorder.sample(app.clone(), now, tick);
        recorder.sample(app.clone(), now + second, tick + Duration::from_secs(1));
        assert!(
            recorder
                .sample(
                    Observation::Unavailable("no foreground application bundle"),
                    now + second * 2,
                    tick + Duration::from_secs(2),
                )
                .is_none()
        );
        assert!(
            recorder
                .sample(app, now + second * 3, tick + Duration::from_secs(3),)
                .is_none()
        );
        let event = recorder.finish().unwrap();
        assert_eq!(event.started_at, now);
        assert_eq!(event.ended_at, now + second * 3);
    }

    #[test]
    fn preserves_an_app_seen_in_only_one_sample() {
        let mut recorder = Recorder::default();
        let now = Utc::now();
        let tick = Instant::now();
        let first = Observation::App(crate::platform::App::new("first".into()));
        let second = Observation::App(crate::platform::App::new("second".into()));
        recorder.sample(first, now, tick);
        let event = recorder
            .sample(
                second,
                now + chrono::Duration::seconds(1),
                tick + Duration::from_secs(1),
            )
            .unwrap();
        assert_eq!(event.target, "first");
        assert_eq!((event.ended_at - event.started_at).num_seconds(), 1);
    }
}
