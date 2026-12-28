# WUD-Android

Android client and Rust host for viewing What’s Up Docker updates and receiving alerts.

The [Android app](app) connects to a [Windows host](host) that reads WUD at `http://127.0.0.1:4302`. Replace the example hostname `pc.example.invalid` with your HTTPS hostname before using the app.

Build the app with Android SDK 35 and the host with Rust and Cargo.

```powershell
.\gradlew.bat :app:assembleDebug
cargo build --release --locked --manifest-path host/Cargo.toml
```

The [release ZIP](https://github.com/ShahmLabs/WUD-Android/releases/latest) uses the placeholder hostname and a development signing identity.

## Trace a container status update

[QueryContainers.cjs](host/QueryContainers.cjs) supplies container data to the [Rust host](host/src/main.rs). The host shares observations for up to 12 seconds and adds current command state when serving each request. The [web UI](host/src/web.rs) displays the result.

Use `cargo check --locked --manifest-path host/Cargo.toml` to check host changes without installing the service. [Build.ps1](scripts/Build.ps1) is the Windows packaging step and requires local signing configuration.
