use super::{Failure, header};
use std::io::Read;
use std::time::Duration;
use tiny_http::{Header, Method, Request, Response};
use ureq::{Agent, Body, http};

const WUD: &str = "http://127.0.0.1:4302";

pub fn agent() -> Agent {
    Agent::config_builder()
        .proxy(None)
        .max_redirects(0)
        .http_status_as_error(false)
        .timeout_connect(Some(Duration::from_secs(4)))
        .timeout_recv_response(Some(Duration::from_secs(3610)))
        .build()
        .into()
}

pub fn index(client: &Agent) -> Result<Vec<u8>, Failure> {
    let mut result = client.get(format!("{WUD}/")).call()?;
    if result.status() != 200 {
        return Err("WUD UI unavailable".into());
    }
    Ok(result.body_mut().read_to_vec()?)
}

fn upstream(client: &Agent, request: &mut Request) -> Result<http::Response<Body>, Failure> {
    let mut builder = http::Request::builder()
        .method(request.method().as_str())
        .uri(format!("{WUD}{}", request.url()));
    for name in ["Content-Type", "Accept", "Accept-Language", "Last-Event-ID"] {
        if let Some(value) = header(request, name) {
            builder = builder.header(name, value);
        }
    }
    // Only WUD's own session crosses into WUD. Never forward the mobile key.
    if let Some(cookie) = header(request, "Cookie").and_then(|cookies| {
        cookies
            .split(';')
            .map(str::trim)
            .find(|c| c.starts_with("connect.sid="))
    }) {
        builder = builder.header("Cookie", cookie);
    }
    if request.url().split('?').next() == Some("/auth/login")
        && let Some(auth) = header(request, "Authorization").filter(|s| s.starts_with("Basic "))
    {
        builder = builder.header("Authorization", auth);
    }
    let mut body = Vec::new();
    request.as_reader().take(1_048_577).read_to_end(&mut body)?;
    if body.len() > 1_048_576 {
        return Err("WUD request too large".into());
    }
    Ok(if body.is_empty() {
        client.run(builder.body(())?)?
    } else {
        client.run(builder.body(body)?)?
    })
}

pub fn forward(client: &Agent, mut request: Request, origin: &str) {
    if !request.url().starts_with('/')
        || request.url().starts_with("//")
        || (!matches!(request.method(), Method::Get | Method::Head)
            && header(&request, "Origin") != Some(origin))
    {
        let _ = request.respond(Response::empty(403));
        return;
    }
    let Ok(result) = upstream(client, &mut request) else {
        let _ = request.respond(Response::empty(502));
        return;
    };
    let (parts, body) = result.into_parts();
    let mut response = Response::new(
        tiny_http::StatusCode(parts.status.as_u16()),
        vec![],
        body.into_reader(),
        parts
            .headers
            .get("content-length")
            .and_then(|h| h.to_str().ok()?.parse().ok()),
        None,
    );
    for name in [
        "content-type",
        "content-disposition",
        "cache-control",
        "x-accel-buffering",
    ] {
        if let Some(value) = parts.headers.get(name)
            && let Ok(h) = Header::from_bytes(name, value.as_bytes())
        {
            response.add_header(h);
        }
    }
    if let Some(cookie) = parts
        .headers
        .get("set-cookie")
        .and_then(|h| h.to_str().ok())
        && cookie.starts_with("connect.sid=")
        && let Ok(h) =
            Header::from_bytes("Set-Cookie", format!("{cookie}; Secure; SameSite=Strict"))
    {
        response.add_header(h);
    }
    response.add_header(Header::from_bytes("X-Frame-Options", "DENY").unwrap());
    response.add_header(Header::from_bytes("X-Content-Type-Options", "nosniff").unwrap());
    let _ = request.respond(response);
}
