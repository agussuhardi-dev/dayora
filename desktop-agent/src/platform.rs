#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Observation {
    App(String),
    Idle,
    Unavailable(&'static str),
}

fn target(platform: &str, identity: &str) -> Observation {
    use sha2::{Digest, Sha256};

    let identity = identity.trim();
    if identity.is_empty() {
        return Observation::Unavailable("missing application identity");
    }
    let normalized = identity.to_ascii_lowercase();
    let safe = normalized
        .as_bytes()
        .first()
        .is_some_and(u8::is_ascii_alphanumeric)
        && normalized
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || b"._+-".contains(&byte));
    if safe && normalized == identity && normalized.len() <= 200 {
        Observation::App(format!("{platform}.id.{normalized}"))
    } else {
        Observation::App(format!("{platform}.sha256.{:x}", Sha256::digest(identity)))
    }
}

#[cfg(target_os = "macos")]
pub fn sample() -> Observation {
    use objc2_app_kit::NSWorkspace;

    #[link(name = "CoreGraphics", kind = "framework")]
    unsafe extern "C" {
        fn CGEventSourceSecondsSinceLastEventType(state: i32, event_type: u32) -> f64;
    }

    // Combined session state and any input event. No event contents are read.
    let idle = unsafe { CGEventSourceSecondsSinceLastEventType(0, u32::MAX) };
    if !idle.is_finite() || idle < 0.0 {
        return Observation::Unavailable("idle state unavailable");
    }
    if idle >= 60.0 {
        return Observation::Idle;
    }
    let id = objc2::rc::autoreleasepool(|_| {
        NSWorkspace::sharedWorkspace()
            .frontmostApplication()
            .and_then(|app| app.bundleIdentifier())
            .map(|id| id.to_string())
    });
    match id {
        Some(id) if id == "com.apple.loginwindow" || id == "com.apple.ScreenSaver.Engine" => {
            Observation::Unavailable("screen locked or inactive")
        }
        Some(id) => target("macos.bundle", &id),
        None => Observation::Unavailable("no foreground application bundle"),
    }
}

#[cfg(target_os = "windows")]
pub fn sample() -> Observation {
    use windows_sys::Win32::{
        Foundation::CloseHandle,
        Storage::Packaging::Appx::GetApplicationUserModelId,
        System::Threading::{
            OpenProcess, PROCESS_QUERY_LIMITED_INFORMATION, QueryFullProcessImageNameW,
        },
        UI::{
            Input::KeyboardAndMouse::{GetLastInputInfo, LASTINPUTINFO},
            WindowsAndMessaging::{GetForegroundWindow, GetWindowThreadProcessId},
        },
    };

    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn GetTickCount() -> u32;
    }
    let mut input = LASTINPUTINFO {
        cbSize: size_of::<LASTINPUTINFO>() as u32,
        dwTime: 0,
    };
    if unsafe { GetLastInputInfo(&mut input) } == 0 {
        return Observation::Unavailable("idle state unavailable");
    }
    if unsafe { GetTickCount() }.wrapping_sub(input.dwTime) >= 60_000 {
        return Observation::Idle;
    }
    let window = unsafe { GetForegroundWindow() };
    let mut pid = 0;
    if window.is_null() || unsafe { GetWindowThreadProcessId(window, &mut pid) } == 0 {
        return Observation::Unavailable("no foreground window");
    }
    let process = unsafe { OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid) };
    if process.is_null() {
        return Observation::Unavailable("cannot resolve the foreground process");
    }
    let mut app_id = [0u16; 256];
    let mut id_size = app_id.len() as u32;
    if unsafe { GetApplicationUserModelId(process, &mut id_size, app_id.as_mut_ptr()) } == 0 {
        unsafe { CloseHandle(process) };
        if unsafe { GetForegroundWindow() } != window {
            return Observation::Unavailable("foreground application changed");
        }
        let end = app_id
            .iter()
            .position(|&byte| byte == 0)
            .unwrap_or(app_id.len());
        return target(
            "windows.app",
            &String::from_utf16_lossy(&app_id[..end]).to_lowercase(),
        );
    }
    let mut path = vec![0u16; 32768];
    let mut size = path.len() as u32;
    let result = unsafe { QueryFullProcessImageNameW(process, 0, path.as_mut_ptr(), &mut size) };
    unsafe { CloseHandle(process) };
    if result == 0 || unsafe { GetForegroundWindow() } != window {
        return Observation::Unavailable("foreground executable changed or could not be resolved");
    }
    let identity = String::from_utf16_lossy(&path[..size as usize]).to_lowercase();
    target("windows.exe", &identity)
}

#[cfg(target_os = "linux")]
pub fn sample() -> Observation {
    use std::{env, process::Command};

    fn output(program: &str, args: &[&str]) -> Option<String> {
        let result = Command::new(program).args(args).output().ok()?;
        result
            .status
            .success()
            .then(|| String::from_utf8_lossy(&result.stdout).into_owned())
    }

    let session = env::var("XDG_SESSION_TYPE").unwrap_or_default();
    if session == "wayland" || env::var_os("WAYLAND_DISPLAY").is_some() {
        return Observation::Unavailable("Wayland focus capture is not supported in this build");
    }
    if env::var_os("DISPLAY").is_none() {
        return Observation::Unavailable("no X11 display");
    }
    let idle = output("xprintidle", &[]).and_then(|text| text.trim().parse::<u64>().ok());
    match idle {
        Some(ms) if ms >= 60_000 => return Observation::Idle,
        Some(_) => (),
        None => return Observation::Unavailable("X11 idle probe failed; install xprintidle"),
    }
    let active = || {
        output("xprop", &["-root", "_NET_ACTIVE_WINDOW"])
            .and_then(|result| result.split_whitespace().last().map(str::to_owned))
            .filter(|id| {
                id != "0x0"
                    && id.starts_with("0x")
                    && id[2..].bytes().all(|b| b.is_ascii_hexdigit())
            })
    };
    let Some(window) = active() else {
        return Observation::Unavailable("no active X11 window");
    };
    let Some(properties) = output(
        "xprop",
        &["-id", &window, "_GTK_APPLICATION_ID", "_NET_WM_PID"],
    ) else {
        return Observation::Unavailable("X11 window properties unavailable");
    };
    if active().as_deref() != Some(window.as_str()) {
        return Observation::Unavailable("foreground X11 window changed");
    }
    if let Some(id) = properties
        .lines()
        .find(|line| line.starts_with("_GTK_APPLICATION_ID("))
        .and_then(|line| line.split('"').nth(1))
        .filter(|id| !id.is_empty())
    {
        return target("linux.desktop", id);
    }
    if !env::var("DISPLAY")
        .is_ok_and(|display| display.starts_with(':') || display.starts_with("unix:"))
    {
        return Observation::Unavailable("executable identity requires a local X11 session");
    }
    let path = properties
        .lines()
        .find(|line| line.starts_with("_NET_WM_PID("))
        .and_then(|line| line.split('=').nth(1))
        .and_then(|s| s.trim().parse::<u32>().ok())
        .and_then(|pid| std::fs::read_link(format!("/proc/{pid}/exe")).ok());
    match path.and_then(|path| path.into_os_string().into_string().ok()) {
        Some(path) => target("linux.exe", &path),
        None => Observation::Unavailable("could not resolve an X11 application ID or executable"),
    }
}

#[cfg(not(any(target_os = "macos", target_os = "windows", target_os = "linux")))]
pub fn sample() -> Observation {
    Observation::Unavailable("unsupported OS")
}
