use reqwest::Url;

fn web_domain(address: &str) -> Option<String> {
    let url = Url::parse(address.trim()).ok()?;
    if !matches!(url.scheme(), "http" | "https") {
        return None;
    }
    let domain = url.domain()?.trim_end_matches('.');
    if !domain.contains('.')
        || domain.len() > 253
        || !domain.split('.').all(|part| {
            !part.is_empty() && part.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'-')
        })
    {
        return None;
    }
    Some(domain.to_owned())
}

#[cfg(target_os = "macos")]
pub use macos::{Browser, Sampler};

#[cfg(target_os = "macos")]
mod macos {
    use super::web_domain;
    use std::{
        process::{Child, Command, Stdio},
        time::{Duration, Instant},
    };

    #[derive(Clone, Copy, Debug, PartialEq, Eq)]
    pub enum Browser {
        Safari,
        Chrome,
        Edge,
        Brave,
    }

    impl Browser {
        pub fn from_bundle(bundle: &str) -> Option<Self> {
            match bundle.to_ascii_lowercase().as_str() {
                "com.apple.safari" => Some(Self::Safari),
                "com.google.chrome" => Some(Self::Chrome),
                "com.microsoft.edgemac" => Some(Self::Edge),
                "com.brave.browser" => Some(Self::Brave),
                _ => None,
            }
        }

        fn script(self) -> String {
            let (bundle, tab) = match self {
                Self::Safari => ("com.apple.Safari", "current tab"),
                Self::Chrome => ("com.google.Chrome", "active tab"),
                Self::Edge => ("com.microsoft.edgemac", "active tab"),
                Self::Brave => ("com.brave.Browser", "active tab"),
            };
            format!(
                "with timeout of 20 seconds\n+                 if application id \"{bundle}\" is running then\n+                 tell application id \"{bundle}\"\n+                 if (count of windows) > 0 then return URL of {tab} of front window\n+                 end tell\nend if\nend timeout"
            )
        }
    }

    #[derive(Default)]
    pub struct Sampler {
        active: Option<Browser>,
        child: Option<(Child, Instant)>,
        last_domain: Option<(String, Instant)>,
        retry_after: Option<Instant>,
    }

    impl Sampler {
        pub fn sample(&mut self, browser: Option<Browser>, now: Instant) -> Option<String> {
            if browser != self.active {
                self.stop_request();
                self.active = browser;
                self.last_domain = None;
                self.retry_after = None;
            }
            let browser = browser?;
            if let Some((child, started)) = self.child.as_mut() {
                match child.try_wait() {
                    Ok(Some(status)) if status.success() => {
                        let (child, _) = self.child.take().unwrap();
                        self.last_domain = child
                            .wait_with_output()
                            .ok()
                            .and_then(|output| web_domain(&String::from_utf8_lossy(&output.stdout)))
                            .map(|domain| (domain, now));
                    }
                    Ok(None) if now.duration_since(*started) < Duration::from_secs(25) => {}
                    _ => {
                        self.stop_request();
                        self.last_domain = None;
                        self.retry_after = Some(now + Duration::from_secs(30));
                    }
                }
            }
            if self.child.is_none() && self.retry_after.is_none_or(|retry| now >= retry) {
                match Command::new("/usr/bin/osascript")
                    .args(["-e", &browser.script()])
                    .stdin(Stdio::null())
                    .stdout(Stdio::piped())
                    .stderr(Stdio::null())
                    .spawn()
                {
                    Ok(child) => self.child = Some((child, now)),
                    Err(_) => self.retry_after = Some(now + Duration::from_secs(30)),
                }
            }
            self.last_domain
                .as_ref()
                .filter(|(_, seen)| now.duration_since(*seen) < Duration::from_secs(3))
                .map(|(domain, _)| domain.clone())
        }

        fn stop_request(&mut self) {
            if let Some((mut child, _)) = self.child.take() {
                let _ = child.kill();
                let _ = child.wait();
            }
        }
    }

    impl Drop for Sampler {
        fn drop(&mut self) {
            self.stop_request();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::web_domain;

    #[test]
    fn captures_only_public_style_http_hostnames_without_url_details() {
        assert_eq!(
            web_domain("https://user:pass@Example.com:443/path?q=secret#x").as_deref(),
            Some("example.com")
        );
        for unsupported in [
            "chrome://settings",
            "file:///Users/private",
            "https://127.0.0.1/",
            "http://localhost/",
        ] {
            assert_eq!(web_domain(unsupported), None);
        }
    }
}
