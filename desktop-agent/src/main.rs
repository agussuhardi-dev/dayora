#[cfg(any(target_os = "macos", test))]
mod browser;
mod platform;
mod recorder;

use chrono::Utc;
use reqwest::{Url, blocking::Client, redirect::Policy};
use rusqlite::{Connection, OptionalExtension, params};
use serde_json::Value;
use std::{
    collections::HashSet,
    env,
    error::Error,
    io::{self, BufRead, Write},
    path::{Path, PathBuf},
    sync::{
        Arc, RwLock,
        atomic::{AtomicBool, Ordering},
    },
    thread,
    time::{Duration, Instant},
};
use uuid::Uuid;

type Result<T> = std::result::Result<T, Box<dyn Error>>;

fn queue(path: &Path) -> Result<Connection> {
    let mut options = std::fs::OpenOptions::new();
    options.create(true).append(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    options.open(path)?;
    let db = Connection::open(path)?;
    db.busy_timeout(Duration::from_secs(5))?;
    db.execute_batch(
        "CREATE TABLE IF NOT EXISTS events (id TEXT PRIMARY KEY, payload TEXT NOT NULL);
         CREATE TABLE IF NOT EXISTS destination (slot INTEGER PRIMARY KEY CHECK (slot = 1), value TEXT NOT NULL);",
    )?;
    #[cfg(target_os = "macos")]
    db.execute_batch("CREATE TABLE IF NOT EXISTS app_icons (target TEXT PRIMARY KEY, png TEXT NOT NULL, synced_at INTEGER)")?;
    Ok(db)
}

#[derive(serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
struct Exclusion {
    target_type: String,
    target: String,
}

#[derive(Default)]
struct RecordingPolicy {
    apps: HashSet<String>,
    #[cfg(target_os = "macos")]
    domains: HashSet<String>,
}

impl From<Vec<Exclusion>> for RecordingPolicy {
    fn from(entries: Vec<Exclusion>) -> Self {
        let mut policy = Self::default();
        for entry in entries {
            match entry.target_type.as_str() {
                "APP" => {
                    policy.apps.insert(entry.target);
                }
                #[cfg(target_os = "macos")]
                "DOMAIN" => {
                    policy.domains.insert(entry.target);
                }
                _ => {}
            }
        }
        policy
    }
}

fn fetch_recording_policy(client: &Client, endpoint: &Url, token: &str) -> Result<Vec<Exclusion>> {
    let policy_url = endpoint.join("exclusions")?;
    Ok(client
        .get(policy_url)
        .bearer_auth(token)
        .send()?
        .error_for_status()?
        .json()?)
}

fn enqueue(db: &Connection, event: recorder::Event) -> Result<()> {
    db.execute(
        "INSERT INTO events VALUES (?1, ?2)",
        params![event.id.to_string(), serde_json::to_string(&event)?],
    )?;
    #[cfg(target_os = "macos")]
    if let Some((target, bundle)) = event.icon_identity() {
        if let Err(error) = cache_app_icon(db, target, bundle) {
            eprintln!("Could not queue an app icon: {error}");
        }
    }
    Ok(())
}

#[cfg(target_os = "macos")]
fn cache_app_icon(db: &Connection, target: &str, bundle: &str) -> Result<()> {
    db.execute(
        "UPDATE app_icons SET synced_at=NULL WHERE target=?1 AND synced_at < unixepoch()-86400",
        [target],
    )?;
    let cached: bool = db.query_row(
        "SELECT EXISTS(SELECT 1 FROM app_icons WHERE target=?1)",
        [target],
        |row| row.get(0),
    )?;
    if cached {
        return Ok(());
    }
    let current = env::current_exe()?;
    let Some(contents) = current.parent().and_then(Path::parent) else {
        return Ok(());
    };
    let helper = contents.join("MacOS/DayoraAgent");
    if !helper.is_file() {
        return Ok(());
    }
    let output = std::process::Command::new(helper)
        .args(["--app-icon", bundle])
        .output()?;
    if output.status.success() && output.stdout.len() <= 22_000 {
        let png = std::str::from_utf8(&output.stdout)?.trim();
        if !png.is_empty() {
            db.execute(
                "INSERT OR IGNORE INTO app_icons(target,png) VALUES (?1,?2)",
                params![target, png],
            )?;
        }
    }
    Ok(())
}

#[cfg(target_os = "macos")]
fn pending_app_icons(db: &Connection) -> Result<Vec<(String, String)>> {
    let mut statement = db.prepare(
        "SELECT target,png FROM app_icons WHERE synced_at IS NULL ORDER BY rowid LIMIT 20",
    )?;
    let pending = statement
        .query_map([], |row| {
            Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
        })?
        .collect::<std::result::Result<Vec<_>, _>>()?;
    Ok(pending)
}

#[cfg(target_os = "macos")]
fn upload_app_icons(
    db: &Connection,
    client: &Client,
    endpoint: &Url,
    token: &str,
    pending: Vec<(String, String)>,
) -> Result<()> {
    if pending.is_empty() {
        return Ok(());
    }
    let icons: Vec<_> = pending
        .iter()
        .map(|(target, png)| serde_json::json!({ "target":target, "png":png }))
        .collect();
    client
        .put(endpoint.join("icons")?)
        .bearer_auth(token)
        .json(&serde_json::json!({ "icons": icons }))
        .send()?
        .error_for_status()?;
    for (target, _) in pending {
        db.execute(
            "UPDATE app_icons SET synced_at=unixepoch() WHERE target=?1",
            [target],
        )?;
    }
    Ok(())
}

fn record(path: &Path, credentials: Option<(Url, String)>) -> Result<()> {
    let mut lock_path = path.as_os_str().to_owned();
    lock_path.push(".record.lock");
    let lock = std::fs::OpenOptions::new()
        .create(true)
        .truncate(false)
        .write(true)
        .open(lock_path)?;
    lock.try_lock()
        .map_err(|_| "Cannot lock the queue; another recorder may already be running")?;
    let mut db = queue(path)?;
    if let Some((endpoint, _)) = &credentials {
        bind(&mut db, endpoint)?;
    }
    db.execute_batch("CREATE TABLE IF NOT EXISTS recording_policy (slot INTEGER PRIMARY KEY CHECK (slot = 1), value TEXT NOT NULL)")?;
    let cached: Option<String> = db
        .query_row(
            "SELECT value FROM recording_policy WHERE slot=1",
            [],
            |row| row.get(0),
        )
        .optional()?;
    let policy = Arc::new(RwLock::new(
        cached
            .and_then(|value| serde_json::from_str::<Vec<Exclusion>>(&value).ok())
            .map(RecordingPolicy::from),
    ));
    let running = Arc::new(AtomicBool::new(true));
    let flag = Arc::clone(&running);
    ctrlc::set_handler(move || flag.store(false, Ordering::Relaxed))?;
    let sync_worker = credentials.map(|(endpoint, token)| {
        let path = path.to_path_buf();
        let running = Arc::clone(&running);
        let policy = Arc::clone(&policy);
        thread::spawn(move || -> std::result::Result<(), String> {
            let mut db = queue(&path).map_err(|error| error.to_string())?;
            let client = Client::builder()
                .timeout(Duration::from_secs(5))
                .redirect(Policy::none())
                .build()
                .map_err(|error| error.to_string())?;
            let mut previous = "";
            while running.load(Ordering::Relaxed) {
                let status = connection_status(&endpoint, &token);
                if status != previous {
                    println!("Dayora: {status}");
                    previous = status;
                }
                if status == "Connected" {
                    if let Ok(entries) = fetch_recording_policy(&client, &endpoint, &token) {
                        let value =
                            serde_json::to_string(&entries).map_err(|error| error.to_string())?;
                        *policy.write().unwrap() = Some(entries.into());
                        if let Err(error) = db.execute(
                            "INSERT OR REPLACE INTO recording_policy VALUES (1,?1)",
                            [value],
                        ) {
                            eprintln!("Could not cache recording exclusions: {error}");
                        }
                    }
                    #[cfg(target_os = "macos")]
                    let pending_icons = pending_app_icons(&db);
                    match upload(&mut db, &endpoint, &token) {
                        Err(error) => eprintln!("Sync pending: {error}"),
                        Ok(()) => {
                            #[cfg(target_os = "macos")]
                            if let Err(error) = pending_icons.and_then(|icons| {
                                upload_app_icons(&db, &client, &endpoint, &token, icons)
                            }) {
                                eprintln!("App icon sync pending: {error}");
                            }
                        }
                    }
                }
                for _ in 0..30 {
                    if !running.load(Ordering::Relaxed) {
                        return Ok(());
                    }
                    thread::sleep(Duration::from_secs(1));
                }
            }
            Ok(())
        })
    });
    let result = capture(&db, &running, &policy);
    running.store(false, Ordering::Relaxed);
    if let Some(worker) = sync_worker {
        worker
            .join()
            .map_err(|_| "Sync worker stopped unexpectedly")?
            .map_err(|error| -> Box<dyn Error> { error.into() })?;
    }
    result
}

fn capture(
    db: &Connection,
    running: &AtomicBool,
    policy: &RwLock<Option<RecordingPolicy>>,
) -> Result<()> {
    let mut recorder = recorder::Recorder::default();
    let mut previous = None;
    let mut previous_state = None;
    #[cfg(target_os = "macos")]
    let mut browser = browser::Sampler::default();
    while running.load(Ordering::Relaxed) {
        let observation = platform::sample();
        if previous.as_ref() != Some(&observation) {
            if let platform::Observation::Unavailable(reason) = observation {
                eprintln!("Recording unavailable: {reason}");
            }
            previous = Some(observation.clone());
        }
        let tick = Instant::now();
        let now = Utc::now();
        let (event, state) = {
            let rules = policy.read().unwrap();
            let excluded = matches!(&observation, platform::Observation::App(app)
                if rules.as_ref().is_some_and(|rules| rules.apps.contains(&app.target)));
            #[cfg(target_os = "macos")]
            let observation = {
                let active_browser = match (&observation, rules.as_ref()) {
                    // Start domain collection after this server supplies its exclusion policy.
                    (platform::Observation::App(app), Some(_)) if !excluded => app.browser,
                    _ => None,
                };
                match (observation, browser.sample(active_browser, tick)) {
                    (platform::Observation::App(app), Some((domain, title))) => {
                        platform::Observation::Site { app, domain, title }
                    }
                    (platform::Observation::App(mut app), _)
                        if !excluded && rules.is_some() && app.browser.is_none() =>
                    {
                        app.window_title = platform::window_title(app.pid);
                        platform::Observation::App(app)
                    }
                    (observation, _) => observation,
                }
            };
            #[cfg(target_os = "macos")]
            let excluded = excluded
                || matches!((&observation, rules.as_ref()),
                (platform::Observation::Site { domain, .. }, Some(rules)) if rules.domains.contains(domain));
            let state = if excluded {
                "foreground activity excluded by Privacy"
            } else {
                match observation {
                    platform::Observation::Idle => "waiting for an active screen",
                    platform::Observation::Unavailable(_) => "waiting for a foreground application",
                    _ => "recording foreground activity",
                }
            };
            let recorded = if excluded {
                platform::Observation::Idle
            } else {
                observation
            };
            (recorder.sample(recorded, now, tick), state)
        };
        if previous_state != Some(state) {
            println!("Recorder: {state}");
            previous_state = Some(state);
        }
        if let Some(event) = event {
            enqueue(db, event)?;
        }
        platform::wait_for_next_sample();
    }
    if let Some(event) = recorder.finish() {
        enqueue(db, event)?;
    }
    Ok(())
}

fn credentials() -> Result<(Url, String)> {
    let base = Url::parse(&env::var("DAYORA_AGENT_ORIGIN")?)?;
    if base.scheme() != "https"
        || base.host_str().is_none()
        || base.path() != "/"
        || base.query().is_some()
        || base.fragment().is_some()
        || !base.username().is_empty()
        || base.password().is_some()
    {
        return Err("DAYORA_AGENT_ORIGIN must be an HTTPS origin".into());
    }
    let device = Uuid::parse_str(&env::var("DAYORA_AGENT_DEVICE_ID")?)?;
    let token = env::var("DAYORA_AGENT_TOKEN")?;
    let endpoint = base.join(&format!("api/activity/agents/{device}/events"))?;
    Ok((endpoint, token))
}

fn bind(db: &mut Connection, endpoint: &Url) -> Result<()> {
    let tx = db.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
    tx.execute(
        "INSERT OR IGNORE INTO destination VALUES (1, ?1)",
        [endpoint.as_str()],
    )?;
    let bound: String = tx.query_row("SELECT value FROM destination WHERE slot=1", [], |row| {
        row.get(0)
    })?;
    if bound != endpoint.as_str() {
        return Err("Queue belongs to another origin or device; use a separate queue file".into());
    }
    tx.commit()?;
    Ok(())
}

fn upload(db: &mut Connection, endpoint: &Url, token: &str) -> Result<()> {
    let client = Client::builder()
        .timeout(Duration::from_secs(15))
        .redirect(Policy::none())
        .build()?;
    let mut after = 0;
    let mut rejected = 0;
    loop {
        let pending = {
            let mut rows = db.prepare(
                "SELECT rowid,id,payload FROM events WHERE rowid>?1 ORDER BY rowid LIMIT 100",
            )?;
            rows.query_map([after], |row| {
                Ok((
                    row.get::<_, i64>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, String>(2)?,
                ))
            })?
            .collect::<std::result::Result<Vec<_>, _>>()?
        };
        if pending.is_empty() {
            break;
        }
        after = pending.last().unwrap().0;
        rejected += upload_batch(db, &client, endpoint, token, &pending)?;
    }
    if rejected > 0 {
        return Err(format!("{rejected} rejected Activity events retained for retry").into());
    }
    Ok(())
}

fn upload_batch(
    db: &mut Connection,
    client: &Client,
    endpoint: &Url,
    token: &str,
    pending: &[(i64, String, String)],
) -> Result<usize> {
    let events: Vec<Value> = pending
        .iter()
        .map(|(_, _, payload)| serde_json::from_str(payload))
        .collect::<std::result::Result<_, _>>()?;
    let response = client
        .post(endpoint.clone())
        .bearer_auth(token)
        .json(&serde_json::json!({ "events": events }))
        .send()?;
    let status = response.status();
    if matches!(
        status,
        reqwest::StatusCode::BAD_REQUEST | reqwest::StatusCode::CONFLICT
    ) {
        if pending.len() == 1 {
            return Ok(1);
        }
        let (first, second) = pending.split_at(pending.len() / 2);
        return Ok(upload_batch(db, client, endpoint, token, first)?
            + upload_batch(db, client, endpoint, token, second)?);
    }
    if !status.is_success() {
        return Err(format!("Sync returned HTTP {status}; queue retained").into());
    }
    #[derive(serde::Deserialize)]
    struct Receipt {
        stored: usize,
        duplicates: usize,
        ignored: usize,
    }
    let receipt: Receipt = response.json()?;
    if receipt.stored + receipt.duplicates + receipt.ignored != pending.len() {
        return Err("Unexpected server receipt; queue retained".into());
    }
    let tx = db.transaction()?;
    for (_, id, _) in pending {
        tx.execute("DELETE FROM events WHERE id=?1", [id])?;
    }
    tx.commit()?;
    println!(
        "Synced {} new, {} duplicate, {} ignored",
        receipt.stored, receipt.duplicates, receipt.ignored
    );
    Ok(0)
}

const ORIGIN: &str = match option_env!("DAYORA_BUILD_ORIGIN") {
    Some(origin) => origin,
    None => "https://dayora.mocking.biz.id",
};

fn agent_home() -> Result<PathBuf> {
    #[cfg(target_os = "macos")]
    let path = PathBuf::from(env::var_os("HOME").ok_or("Home directory unavailable")?)
        .join("Library/Application Support/Dayora Agent");
    #[cfg(target_os = "windows")]
    let path =
        PathBuf::from(env::var_os("LOCALAPPDATA").ok_or("Local application data unavailable")?)
            .join("Dayora Agent");
    #[cfg(not(any(target_os = "macos", target_os = "windows")))]
    let path = env::var_os("XDG_DATA_HOME")
        .filter(|p| Path::new(p).is_absolute())
        .map(PathBuf::from)
        .or_else(|| env::var_os("HOME").map(|home| PathBuf::from(home).join(".local/share")))
        .ok_or("Home directory unavailable")?
        .join("dayora-agent");

    let mut builder = std::fs::DirBuilder::new();
    builder.recursive(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::DirBuilderExt;
        builder.mode(0o700);
    }
    builder.create(&path)?;
    Ok(path)
}

fn pairing(code: &str) -> Result<(Uuid, Url, String)> {
    let (device, token) = code
        .trim()
        .split_once('.')
        .ok_or("Invalid Dayora connection code")?;
    let device = Uuid::parse_str(device)?;
    if token.len() != 43
        || !token
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
    {
        return Err("Invalid Dayora connection code".into());
    }
    let origin = Url::parse(ORIGIN)?;
    if origin.scheme() != "https"
        || origin.host_str().is_none()
        || origin.path() != "/"
        || origin.query().is_some()
        || origin.fragment().is_some()
        || !origin.username().is_empty()
        || origin.password().is_some()
    {
        return Err("Build origin must be an HTTPS origin".into());
    }
    let endpoint = origin.join(&format!("api/activity/agents/{device}/events"))?;
    Ok((device, endpoint, token.into()))
}

#[cfg(target_os = "windows")]
fn prompt_windows_pairing(home: &Path) -> Result<()> {
    use windows_sys::Win32::System::Console::{
        ENABLE_ECHO_INPUT, GetConsoleMode, GetStdHandle, STD_INPUT_HANDLE, SetConsoleMode,
    };
    let _ = std::process::Command::new("explorer.exe")
        .arg(format!("{ORIGIN}/activity"))
        .spawn();
    println!("Create a Windows code in Activity > Desktop agents.");
    print!("Dayora connection code: ");
    io::stdout().flush()?;
    let input = unsafe { GetStdHandle(STD_INPUT_HANDLE) };
    let mut mode = 0;
    if unsafe { GetConsoleMode(input, &mut mode) } == 0
        || unsafe { SetConsoleMode(input, mode & !ENABLE_ECHO_INPUT) } == 0
    {
        return Err("Open Dayora Agent in an interactive console to connect".into());
    }
    let mut code = String::new();
    let result = io::stdin().lock().read_line(&mut code);
    unsafe { SetConsoleMode(input, mode) };
    println!();
    result?;
    store_pairing(home, &code)
}

fn save_pairing(home: &Path) -> Result<()> {
    let mut code = String::new();
    io::stdin().lock().read_line(&mut code)?;
    store_pairing(home, &code)
}

fn check_connection(endpoint: &Url, token: &str) -> Result<reqwest::StatusCode> {
    Ok(Client::builder()
        .timeout(Duration::from_secs(10))
        .redirect(Policy::none())
        .build()?
        .get(endpoint.join("connection")?)
        .bearer_auth(token)
        .send()?
        .status())
}

fn connection_status(endpoint: &Url, token: &str) -> &'static str {
    match check_connection(endpoint, token) {
        Ok(reqwest::StatusCode::NO_CONTENT) => "Connected",
        Ok(reqwest::StatusCode::UNAUTHORIZED | reqwest::StatusCode::FORBIDDEN) => "Not connected",
        _ => "Server unreachable",
    }
}

fn saved_connection_status() -> Result<&'static str> {
    let code = match std::fs::read_to_string(agent_home()?.join("connection")) {
        Ok(code) => code,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok("Not connected"),
        Err(error) => return Err(error.into()),
    };
    match pairing(&code) {
        Ok((_, endpoint, token)) => Ok(connection_status(&endpoint, &token)),
        Err(_) => Ok("Not connected"),
    }
}

fn store_pairing(home: &Path, code: &str) -> Result<()> {
    let (_, endpoint, token) = pairing(code)?;
    let status = check_connection(&endpoint, &token)?;
    if status != reqwest::StatusCode::NO_CONTENT {
        return Err(format!("Dayora rejected the connection code (HTTP {status})").into());
    }
    let temporary = home.join(format!("pairing-{}.tmp", Uuid::new_v4()));
    let result = (|| -> Result<()> {
        let mut options = std::fs::OpenOptions::new();
        options.create_new(true).write(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        let mut file = options.open(&temporary)?;
        file.write_all(code.trim().as_bytes())?;
        file.sync_all()?;
        drop(file);
        std::fs::rename(&temporary, home.join("connection"))?;
        Ok(())
    })();
    if result.is_err() {
        let _ = std::fs::remove_file(&temporary);
    }
    result
}

fn logout() -> Result<()> {
    let path = agent_home()?.join("connection");
    let code = match std::fs::read_to_string(&path) {
        Ok(code) => code,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(()),
        Err(error) => return Err(error.into()),
    };
    if let Ok((_, endpoint, token)) = pairing(&code) {
        let status = Client::builder()
            .timeout(Duration::from_secs(10))
            .redirect(Policy::none())
            .build()?
            .delete(endpoint.join("connection")?)
            .bearer_auth(token)
            .send()?
            .status();
        if !matches!(
            status,
            reqwest::StatusCode::NO_CONTENT | reqwest::StatusCode::UNAUTHORIZED
        ) {
            return Err(format!("Could not revoke the device (HTTP {status})").into());
        }
    }
    std::fs::remove_file(path)?;
    Ok(())
}

fn main() -> Result<()> {
    let args: Vec<_> = env::args_os().skip(1).collect();
    match args.as_slice() {
        [] => {
            let home = agent_home()?;
            #[cfg(target_os = "windows")]
            if !home.join("connection").exists() {
                prompt_windows_pairing(&home)?;
            }
            let code = std::fs::read_to_string(home.join("connection"))
                .map_err(|_| "Connect the agent first with dayora-agent pair")?;
            let (device, endpoint, token) = pairing(&code)?;
            record(&home.join(format!("{device}.sqlite")), Some((endpoint, token)))
        }
        [command] if command == "origin" => { println!("{ORIGIN}"); Ok(()) }
        [command] if command == "pair" => save_pairing(&agent_home()?),
        [command] if command == "logout" => logout(),
        [command] if command == "status" => {
            println!("{}", saved_connection_status()?);
            Ok(())
        }
        [command] if command == "probe" => {
            println!("{:?}", platform::sample());
            Ok(())
        }
        [command, file] if command == "record" => record(Path::new(file), None),
        [command, file] if command == "run" => record(Path::new(file), Some(credentials()?)),
        [command, file] if command == "sync" => {
            let (endpoint, token) = credentials()?;
            let mut db = queue(Path::new(file))?;
            bind(&mut db, &endpoint)?;
            upload(&mut db, &endpoint, &token)
        },
        _ => Err("Usage: dayora-agent [pair | probe | status | logout] | record <queue.sqlite> | run <queue.sqlite> | sync <queue.sqlite>".into()),
    }
}
