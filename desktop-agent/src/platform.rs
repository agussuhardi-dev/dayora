#[derive(Clone, Debug, PartialEq, Eq)]
pub struct App {
    pub target: String,
    pub name: Option<String>,
    #[cfg(target_os = "macos")]
    pub browser: Option<crate::browser::Browser>,
}

impl App {
    pub fn new(target: String) -> Self {
        Self {
            target,
            name: None,
            #[cfg(target_os = "macos")]
            browser: None,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Observation {
    App(App),
    #[cfg(any(target_os = "macos", test))]
    Site {
        app: App,
        domain: String,
    },
    Idle,
    Unavailable(&'static str),
}

#[cfg(any(target_os = "macos", target_os = "windows", target_os = "linux"))]
fn target(platform: &str, identity: &str, name: Option<&str>) -> Observation {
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
    let key = if safe && normalized == identity && normalized.len() <= 200 {
        format!("{platform}.id.{normalized}")
    } else {
        format!("{platform}.sha256.{:x}", Sha256::digest(identity))
    };
    let mut app = App::new(key);
    app.name = name.and_then(app_name);
    Observation::App(app)
}

#[cfg(any(target_os = "macos", target_os = "windows", target_os = "linux"))]
fn app_name(name: &str) -> Option<String> {
    let name: String = name
        .replace(['\0', '\r', '\n'], " ")
        .trim()
        .chars()
        .take(100)
        .collect();
    (!name.is_empty()).then_some(name)
}

#[cfg(target_os = "macos")]
pub fn sample() -> Observation {
    use objc2_app_kit::NSWorkspace;
    use std::ffi::{c_char, c_void};

    #[link(name = "CoreGraphics", kind = "framework")]
    unsafe extern "C" {
        fn CGMainDisplayID() -> u32;
        fn CGDisplayIsAsleep(display: u32) -> u32;
        fn CGSessionCopyCurrentDictionary() -> *const c_void;
    }

    #[link(name = "CoreFoundation", kind = "framework")]
    unsafe extern "C" {
        fn CFDictionaryGetValue(dictionary: *const c_void, key: *const c_void) -> *const c_void;
        fn CFStringCreateWithCString(
            allocator: *const c_void,
            string: *const c_char,
            encoding: u32,
        ) -> *const c_void;
        fn CFRelease(value: *const c_void);
        static kCFBooleanTrue: *const c_void;
    }

    // An awake display can show video or a game without recent keyboard or mouse input.
    if unsafe { CGDisplayIsAsleep(CGMainDisplayID()) != 0 } {
        return Observation::Idle;
    }
    let session = unsafe { CGSessionCopyCurrentDictionary() };
    if session.is_null() {
        return Observation::Unavailable("no graphical session");
    }
    let locked = unsafe {
        // Older systems may omit this property. The foreground loginwindow check still applies.
        const UTF8: u32 = 0x0800_0100;
        let key =
            CFStringCreateWithCString(std::ptr::null(), c"CGSSessionScreenIsLocked".as_ptr(), UTF8);
        let locked = !key.is_null() && CFDictionaryGetValue(session, key) == kCFBooleanTrue;
        if !key.is_null() {
            CFRelease(key);
        }
        CFRelease(session);
        locked
    };
    if locked {
        return Observation::Idle;
    }
    let foreground = objc2::rc::autoreleasepool(|_| {
        let app = NSWorkspace::sharedWorkspace().frontmostApplication()?;
        let id = app.bundleIdentifier()?.to_string();
        let name = app.localizedName().map(|name| name.to_string());
        Some((id, name))
    });
    let Some((id, name)) = foreground else {
        return Observation::Unavailable("no foreground application bundle");
    };
    if id == "com.apple.loginwindow" || id == "com.apple.ScreenSaver.Engine" {
        return Observation::Unavailable("screen locked or inactive");
    }
    match target("macos.bundle", &id, name.as_deref()) {
        Observation::App(mut app) => {
            app.browser = crate::browser::Browser::from_bundle(&id);
            Observation::App(app)
        }
        unavailable => unavailable,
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
        let identity = String::from_utf16_lossy(&app_id[..end]);
        let name = identity.split_once('!').map(|(package, _)| package);
        return target("windows.app", &identity.to_lowercase(), name);
    }
    let mut path = vec![0u16; 32768];
    let mut size = path.len() as u32;
    let result = unsafe { QueryFullProcessImageNameW(process, 0, path.as_mut_ptr(), &mut size) };
    unsafe { CloseHandle(process) };
    if result == 0 || unsafe { GetForegroundWindow() } != window {
        return Observation::Unavailable("foreground executable changed or could not be resolved");
    }
    let path = String::from_utf16_lossy(&path[..size as usize]);
    let name = std::path::Path::new(&path)
        .file_stem()
        .and_then(|name| name.to_str());
    target("windows.exe", &path.to_lowercase(), name)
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
        return target("linux.desktop", id, id.rsplit('.').next());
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
        Some(path) => {
            let name = std::path::Path::new(&path)
                .file_name()
                .and_then(|name| name.to_str());
            target("linux.exe", &path, name)
        }
        None => Observation::Unavailable("could not resolve an X11 application ID or executable"),
    }
}

#[cfg(not(any(target_os = "macos", target_os = "windows", target_os = "linux")))]
pub fn sample() -> Observation {
    Observation::Unavailable("unsupported OS")
}
