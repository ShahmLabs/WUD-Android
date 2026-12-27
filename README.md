# WUD-Android

Android client and Rust host for viewing What’s Up Docker updates and receiving alerts.

The [Android app](app) connects to a [Windows host](host) that reads WUD at `http://127.0.0.1:4302`. Replace the example hostname `pc.example.invalid` with your HTTPS hostname before using the app.

Build the app with Android SDK 35 and the host with Rust and Cargo.

```powershell
.\gradlew.bat :app:assembleDebug
cargo build --release --locked --manifest-path host/Cargo.toml
```

The [release ZIP](https://github.com/ShahmLabs/WUD-Android/releases/latest) uses the placeholder hostname and a development signing identity.
