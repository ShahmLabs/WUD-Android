#![windows_subsystem = "windows"]

mod web;
use hmac::{Hmac, Mac};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::env;
use std::error::Error;
use std::fs;
use std::io::{self, Read};
use std::os::windows::process::CommandExt;
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::sync::{Arc, Mutex, MutexGuard};
use std::thread;
use std::time::{Duration, Instant};
use subtle::ConstantTimeEq;
use tiny_http::{Header, Method, Request, Response, Server, StatusCode};
use wait_timeout::ChildExt;

type Failure = Box<dyn Error + Send + Sync>;
const CREATE_NO_WINDOW: u32 = 0x08000000;
const DOCKER: &str = r"C:\Program Files\Docker\Docker\resources\bin\docker.exe";
const TAILSCALE: &str = r"C:\Program Files\Tailscale\tailscale.exe";
const QUERY: &str = include_str!("../QueryContainers.cjs");
fn hidden_json(program: &str, args: &[&str], timeout: Duration) -> Result<Value, Failure> {
    let mut process = Command::new(program)
        .args(args)
        .creation_flags(CREATE_NO_WINDOW)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()?;
    let stdout = process.stdout.take().expect("piped stdout");
    let reader = thread::spawn(move || {
        let mut data = Vec::new();
        stdout.take(128 * 1024).read_to_end(&mut data)?;
        Ok::<_, io::Error>(data)
    });
    if process.wait_timeout(timeout)?.is_none() {
        let _ = process.kill();
        let _ = process.wait();
        return Err(io::Error::new(io::ErrorKind::TimedOut, "WUD request timed out").into());
    }
    let data = reader
        .join()
        .map_err(|_| io::Error::other("WUD output reader failed"))??;
    Ok(serde_json::from_slice(&data)?)
}

struct Host {
    client: ureq::Agent,
    origin: String,
    login: String,
    secret: String,
    session: String,
    observation: Mutex<Option<(Instant, Arc<Value>)>>,
    command: Mutex<Value>,
}

impl Host {
    fn new() -> Result<Self, Failure> {
        let tailnet = hidden_json(TAILSCALE, &["status", "--json"], Duration::from_secs(8))?;
        let user_id = tailnet["Self"]["UserID"]
            .as_u64()
            .ok_or("Missing Tailscale user")?;
        let login = tailnet["User"][user_id.to_string()]["LoginName"]
            .as_str()
            .filter(|login| !login.is_empty())
            .ok_or("Missing Tailscale login")?;
        let name = tailnet["Self"]["DNSName"]
            .as_str()
            .filter(|name| !name.is_empty())
            .ok_or("Missing Tailscale DNS name")?;
        let secret = fs::read_to_string(
            PathBuf::from(env::var("LOCALAPPDATA")?).join(r"WUD\Mobile\access-key.txt"),
        )?;
        let secret = secret.trim();
        if secret.len() < 32
            || secret.len() > 80
            || !secret
                .bytes()
                .all(|byte| byte.is_ascii_alphanumeric() || b"_+/=-".contains(&byte))
        {
            return Err("Invalid WUD mobile access key".into());
        }
        let mut mac = Hmac::<Sha256>::new_from_slice(secret.as_bytes())?;
        mac.update(b"wud-web-session");
        let session = format!("{:x}", mac.finalize().into_bytes());
        Ok(Self {
            client: web::agent(),
            origin: format!("https://{}:9445", name.trim_end_matches('.')),
            login: login.to_owned(),
            secret: secret.to_owned(),
            session,
            observation: Mutex::new(None),
            command: Mutex::new(Value::Null),
        })
    }

    fn query(&self, args: &[&str], seconds: u64) -> Result<Value, Failure> {
        let mut command = vec![
            "--context",
            "desktop-linux",
            "exec",
            "wud",
            "node",
            "-e",
            QUERY,
        ];
        command.extend_from_slice(args);
        hidden_json(DOCKER, &command, Duration::from_secs(seconds))
    }
    fn observe(&self) -> Arc<Value> {
        let mut cache = lock(&self.observation);
        if let Some((time, status)) = cache.as_ref()
            && time.elapsed() < Duration::from_secs(12)
        {
            return Arc::clone(status);
        }
        let result = self
            .query(&["status"], 10)
            .unwrap_or_else(|_| json!({"ready": false}));
        let result = Arc::new(result);
        *cache = Some((Instant::now(), Arc::clone(&result)));
        result
    }

    fn queue(self: &Arc<Self>, action: String) -> (u16, Value) {
        let mut state = lock(&self.command);
        if state["pending"] == true {
            return (409, json!({"message": "A WUD request is already pending."}));
        }
        let pending = json!({
            "pending": true, "message": "Waiting for WUD…"
        });
        *state = pending.clone();
        drop(state);
        let host = Arc::clone(self);
        thread::spawn(move || {
            let args: Vec<_> = action.splitn(3, '|').collect();
            let result = host.query(&args, 3610).unwrap_or_else(|_| {
                json!({"message": "WUD could not confirm this request. Refresh before trying again."})
            });
            *lock(&host.observation) = None;
            *lock(&host.command) = result;
        });
        (202, pending)
    }

    fn events(&self, previous: &str) -> Value {
        let start = Instant::now();
        loop {
            let status = self.observe();
            let mut changes = Vec::new();
            if let Some(rows) = status["containers"].as_array() {
                for row in rows {
                    if row["update"] == true || row["error"] == true {
                        changes.push((&row["name"], &row["remote"], &row["error"]));
                    }
                }
            }
            let summary = if status["ready"] != true {
                "WUD unavailable".to_owned()
            } else if changes.is_empty() {
                "All tracked images are current".to_owned()
            } else {
                let names = changes
                    .iter()
                    .take(4)
                    .filter_map(|r| r.0.as_str())
                    .collect::<Vec<_>>();
                format!("{} to review · {}", changes.len(), names.join(", "))
            };
            let id = digest(json!([changes, status["ready"]]).to_string().as_bytes());
            if previous != id || start.elapsed() >= Duration::from_secs(16) {
                return json!({"id": id, "summary": summary});
            }
            thread::sleep(Duration::from_secs(2));
        }
    }
}
fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|error| error.into_inner())
}

fn digest(data: &[u8]) -> String {
    format!("{:x}", Sha256::digest(data))
}

fn header<'a>(request: &'a Request, name: &'static str) -> Option<&'a str> {
    let mut matches = request
        .headers()
        .iter()
        .filter(|header| header.field.equiv(name));
    let value = matches.next()?.value.as_str();
    matches.next().is_none().then_some(value)
}

fn equal(left: &str, right: &str) -> bool {
    bool::from(left.as_bytes().ct_eq(right.as_bytes()))
}

fn answer(request: Request, code: u16, content_type: &str, body: Vec<u8>, cookie: Option<String>) {
    let mut response = Response::from_data(body).with_status_code(StatusCode(code));
    for (name, value) in [
        ("Content-Type", content_type),
        ("Cache-Control", "no-store"),
        ("X-Content-Type-Options", "nosniff"),
        ("X-Frame-Options", "DENY"),
        ("Referrer-Policy", "no-referrer"),
    ] {
        response.add_header(Header::from_bytes(name, value).expect("valid response header"));
    }
    if let Some(value) = cookie {
        response.add_header(Header::from_bytes("Set-Cookie", value).expect("valid cookie"));
    }
    let _ = request.respond(response);
}

fn reply(request: Request, code: u16, data: Value) {
    answer(
        request,
        code,
        "application/json; charset=utf-8",
        data.to_string().into_bytes(),
        None,
    );
}

fn handle(mut request: Request, host: &Arc<Host>) {
    if header(&request, "Tailscale-User-Login") != Some(host.login.as_str()) {
        reply(
            request,
            403,
            json!({"message": "Use the WUD owner's Tailscale account."}),
        );
        return;
    }
    let token = header(&request, "Authorization").and_then(|auth| auth.strip_prefix("Bearer "));
    let session = header(&request, "Cookie").and_then(|cookies| {
        cookies
            .split(';')
            .find_map(|cookie| cookie.trim().strip_prefix("wud_session="))
    });
    if !token.is_some_and(|token| equal(token, &host.secret))
        && !session.is_some_and(|session| equal(session, &host.session))
    {
        reply(
            request,
            401,
            json!({"message": "Sign in to WUD on your phone."}),
        );
        return;
    }
    let (path, query) = request.url().split_once('?').unwrap_or((request.url(), ""));
    let (path, query) = (path.to_owned(), query.to_owned());
    match (request.method(), path.as_str()) {
        (&Method::Post, "/api/session") => {
            let cookie = format!(
                "wud_session={}; Path=/; Secure; HttpOnly; SameSite=Strict",
                host.session
            );
            answer(
                request,
                200,
                "application/json; charset=utf-8",
                b"{}".to_vec(),
                Some(cookie),
            );
        }
        (&Method::Get, "/" | "/api/frontend") => {
            let Ok(page) = web::index(&host.client) else {
                reply(
                    request,
                    503,
                    json!({"message": "WUD dashboard unavailable."}),
                );
                return;
            };
            let hash = digest(&page);
            if path == "/api/frontend" {
                reply(request, 200, json!({"sha256": hash}));
            } else if query
                .strip_prefix("sha256=")
                .is_some_and(|expected| expected != hash)
            {
                reply(
                    request,
                    409,
                    json!({"message": "Dashboard changed during download."}),
                );
            } else {
                answer(request, 200, "text/html; charset=utf-8", page, None);
            }
        }
        (&Method::Get, "/api/status") => {
            let mut status = host.observe().as_ref().clone();
            status["command"] = lock(&host.command).clone();
            reply(request, 200, status);
        }
        (&Method::Get, "/api/events") if query.starts_with("after=") => {
            reply(
                request,
                200,
                host.events(query.strip_prefix("after=").unwrap_or("")),
            );
        }
        (&Method::Post, "/api/command") => {
            if header(&request, "Origin") != Some(host.origin.as_str()) {
                reply(
                    request,
                    403,
                    json!({"message": "The request must originate from the WUD dashboard."}),
                );
                return;
            }
            let action = if request
                .body_length()
                .is_some_and(|length| (1..=256).contains(&length))
                && header(&request, "Transfer-Encoding").is_none()
                && header(&request, "Content-Type") == Some("application/json")
            {
                serde_json::from_reader::<_, Value>(request.as_reader())
                    .ok()
                    .and_then(|body| body["action"].as_str().map(str::to_owned))
            } else {
                None
            };
            if let Some(action) =
                action.filter(|action| action.starts_with("scan|") || action.starts_with("update|"))
            {
                let (code, data) = host.queue(action);
                reply(request, code, data);
            } else {
                reply(request, 400, json!({"message": "Unsupported WUD action."}));
            }
        }
        _ => web::forward(&host.client, request, &host.origin),
    }
}

fn run() -> Result<(), Failure> {
    let port = match env::args().nth(1) {
        Some(port) => port.parse::<u16>()?,
        None => 28897,
    };
    let host = Arc::new(Host::new()?);
    let server = Arc::new(Server::http(("127.0.0.1", port))?);
    // Bound the number of concurrent requests, including long-polling phones.
    for _ in 0..7 {
        let server = Arc::clone(&server);
        let host = Arc::clone(&host);
        thread::spawn(move || {
            for request in server.incoming_requests() {
                handle(request, &host);
            }
        });
    }
    for request in server.incoming_requests() {
        handle(request, &host);
    }
    Err("WUD loopback listener stopped".into())
}

fn main() -> std::process::ExitCode {
    let Ok(executable) = env::current_exe() else {
        return std::process::ExitCode::FAILURE;
    };
    let Some(directory) = executable.parent() else {
        return std::process::ExitCode::FAILURE;
    };
    match run() {
        Ok(()) => std::process::ExitCode::SUCCESS,
        Err(error) => {
            let _ = fs::write(directory.join("wud-mobile-error.log"), format!("{error}\n"));
            std::process::ExitCode::FAILURE
        }
    }
}
