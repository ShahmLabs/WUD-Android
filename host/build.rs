use std::{env, path::PathBuf, process::Command};

fn main() {
    if env::var("CARGO_CFG_TARGET_OS").unwrap() != "windows" {
        return;
    }
    println!("cargo:rerun-if-changed=host.rc");
    println!("cargo:rerun-if-env-changed=RC");
    let resource = PathBuf::from(env::var_os("OUT_DIR").unwrap()).join("host.res");
    let status = Command::new(env::var_os("RC").unwrap_or_else(|| "rc.exe".into()))
        .args(["/nologo", "/fo"])
        .arg(&resource)
        .arg("host.rc")
        .status()
        .expect("Use the Windows SDK developer prompt or set RC to rc.exe");
    assert!(status.success(), "Could not compile host.rc");
    println!("cargo:rustc-link-arg={}", resource.display());
}
