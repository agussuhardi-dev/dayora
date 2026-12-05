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

fn browser_tab(output: &str) -> Option<(String, Option<String>)> {
    let (address, title) = output.split_once('\n').unwrap_or((output, ""));
    let title: String = title
        .split(|character: char| character.is_control() || character.is_whitespace())
        .filter(|word| !word.is_empty())
        .collect::<Vec<_>>()
        .join(" ")
        .chars()
        .take(160)
        .collect();
    Some((web_domain(address)?, (!title.is_empty()).then_some(title)))
}

#[cfg(target_os = "macos")]
pub use macos::{Browser, Sampler};

#[cfg(target_os = "macos")]
mod macos {
    use super::browser_tab;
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
            let (bundle, tab, title_property) = match self {
                Self::Safari => ("com.apple.Safari", "current tab", "name"),
                Self::Chrome => ("com.google.Chrome", "active tab", "title"),
                Self::Edge => ("com.microsoft.edgemac", "active tab", "title"),
                Self::Brave => ("com.brave.Browser", "active tab", "title"),
            };
            format!(
                r#"with timeout of 20 seconds
    if application id "{bundle}" is running then
        tell application id "{bundle}"
            if (count of windows) > 0 then
                set selectedTab to {tab} of front window
                set pageAddress to URL of selectedTab
                if pageAddress is missing value then return ""
                set pageTitle to ""
                try
                    if {title_property} of selectedTab is not missing value then set pageTitle to {title_property} of selectedTab
                end try
                return (pageAddress as text) & linefeed & pageTitle
            end if
        end tell
    end if
end timeout"#
            )
        }
    }

    #[derive(Default)]
    pub struct Sampler {
        active: Option<Browser>,
        child: Option<(Child, Instant)>,
        last_tab: Option<((String, Option<String>), Instant)>,
        retry_after: Option<Instant>,
    }

    impl Sampler {
        pub fn sample(
            &mut self,
            browser: Option<Browser>,
            now: Instant,
        ) -> Option<(String, Option<String>)> {
            if browser != self.active {
                self.stop_request();
                self.active = browser;
                self.last_tab = None;
                self.retry_after = None;
            }
            let browser = browser?;
            if let Some((child, started)) = self.child.as_mut() {
                match child.try_wait() {
                    Ok(Some(status)) if status.success() => {
                        let (child, _) = self.child.take().unwrap();
                        self.last_tab = child
                            .wait_with_output()
                            .ok()
                            .and_then(|output| {
                                browser_tab(&String::from_utf8_lossy(&output.stdout))
                            })
                            .map(|domain| (domain, now));
                    }
                    Ok(None) if now.duration_since(*started) < Duration::from_secs(25) => {}
                    Ok(Some(_)) => {
                        let (child, _) = self.child.take().unwrap();
                        let permission_denied = child.wait_with_output().is_ok_and(|output| {
                            String::from_utf8_lossy(&output.stderr).contains("(-1743)")
                        });
                        if permission_denied {
                            eprintln!(
                                "Browser domain unavailable: macOS denied Automation access to {browser:?}."
                            );
                        } else {
                            eprintln!(
                                "Browser domain unavailable: {browser:?} could not read the active tab."
                            );
                        }
                        self.last_tab = None;
                        self.retry_after = Some(now + Duration::from_secs(30));
                    }
                    _ => {
                        eprintln!(
                            "Browser domain unavailable: {browser:?} tab reader did not finish."
                        );
                        self.stop_request();
                        self.last_tab = None;
                        self.retry_after = Some(now + Duration::from_secs(30));
                    }
                }
            }
            if self.child.is_none() && self.retry_after.is_none_or(|retry| now >= retry) {
                match Command::new("/usr/bin/osascript")
                    .args(["-e", &browser.script()])
                    .stdin(Stdio::null())
                    .stdout(Stdio::piped())
                    .stderr(Stdio::piped())
                    .spawn()
                {
                    Ok(child) => self.child = Some((child, now)),
                    Err(_) => {
                        eprintln!("Browser domain unavailable: could not start macOS tab reader.");
                        self.retry_after = Some(now + Duration::from_secs(30));
                    }
                }
            }
            self.last_tab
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

    #[cfg(test)]
    mod tests {
        use super::Browser;

        #[test]
        fn tab_scripts_contain_only_applescript_lines() {
            for browser in [
                Browser::Safari,
                Browser::Chrome,
                Browser::Edge,
                Browser::Brave,
            ] {
                let script = browser.script();
                assert!(
                    !script
                        .lines()
                        .any(|line| line.trim_start().starts_with('+'))
                );
                assert!(script.contains("set pageAddress to URL of selectedTab"));
                assert!(script.contains("& linefeed & pageTitle"));
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{browser_tab, web_domain};

    #[test]
    fn keeps_the_title_and_domain_without_the_full_url() {
        assert_eq!(
            browser_tab("https://example.com/watch?private=yes\nA title\twith\nspacing"),
            Some(("example.com".into(), Some("A title with spacing".into())))
        );
        assert_eq!(
            browser_tab("https://example.com/\n"),
            Some(("example.com".into(), None))
        );
    }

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
