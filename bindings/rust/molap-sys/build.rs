// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

//! Links libmolap, the C library of MOLAP, found in this order:
//! 1. MOLAP_LIB_DIR, a folder holding libmolap.a or the shared library (libmolap.dylib, libmolap.so, molap.dll), or
//!    MOLAP_LIB, the path of one;
//! 2. the shared library built in the repository of MOLAP for the target (api/build/bin/<target>/releaseShared,
//!    by `./gradlew :molap-api:linkReleaseSharedMacosArm64 -PnativeEnabled=true`, LinuxX64, LinuxArm64, MingwX64);
//! 3. the archive of the target pinned in libmolap.sha256, downloaded with curl from
//!    https://www.molap.org/installers/libmolap/<version>/ (or MOLAP_DOWNLOAD_URL) into OUT_DIR and checked against its
//!    SHA-256.
//! A static library is linked into the program, with the system libraries Kotlin/Native's runtime needs; a shared one
//! is found at run time through an rpath to its folder (DEP_MOLAP_LIB_DIR for the build scripts of dependent crates).
//! On Windows with MSVC, the Kotlin/Native static library (built by MinGW) cannot be linked: molap.dll is imported
//! (raw-dylib, src/lib.rs) and copied beside the programs of the build. MOLAP_LINK=dylib prefers the shared library of a
//! folder that has both. On docs.rs (DOCS_RS), nothing is linked.
use sha2::{Digest, Sha256};
use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;

const DEFAULT_URL: &str = "https://www.molap.org/installers/libmolap";

struct Target {
    /// The name of the archives: darwin-arm64, linux-x86_64, linux-aarch64, windows-x86_64.
    platform: &'static str,
    /// The Kotlin/Native target of the repository.
    konan: &'static str,
    /// The file of the shared library.
    shared: &'static str,
}

fn target() -> Target {
    let os = env::var("CARGO_CFG_TARGET_OS").unwrap();
    let arch = env::var("CARGO_CFG_TARGET_ARCH").unwrap();
    match (os.as_str(), arch.as_str()) {
        ("macos", "aarch64") => Target { platform: "darwin-arm64", konan: "macosArm64", shared: "libmolap.dylib" },
        ("linux", "x86_64") => Target { platform: "linux-x86_64", konan: "linuxX64", shared: "libmolap.so" },
        ("linux", "aarch64") => Target { platform: "linux-aarch64", konan: "linuxArm64", shared: "libmolap.so" },
        ("windows", "x86_64") => Target { platform: "windows-x86_64", konan: "mingwX64", shared: "molap.dll" },
        _ => panic!(
            "MOLAP has no build of libmolap for {arch}-{os} (macOS arm64, Linux x86_64 and aarch64, Windows x86_64)"
        ),
    }
}

fn msvc() -> bool {
    env::var("CARGO_CFG_TARGET_ENV").as_deref() == Ok("msvc")
}

fn main() {
    for var in ["MOLAP_LIB_DIR", "MOLAP_LIB", "MOLAP_LINK", "MOLAP_DOWNLOAD_URL", "DOCS_RS"] {
        println!("cargo:rerun-if-env-changed={var}");
    }
    println!("cargo:rerun-if-changed=libmolap.sha256");
    if env::var_os("DOCS_RS").is_some() {
        return;
    }
    let target = target();
    let prefer_shared = msvc() || env::var("MOLAP_LINK").as_deref() == Ok("dylib");

    let dir = if let Ok(dir) = env::var("MOLAP_LIB_DIR") {
        PathBuf::from(dir)
    } else if let Ok(lib) = env::var("MOLAP_LIB") {
        PathBuf::from(lib).parent().expect("MOLAP_LIB: the path of libmolap").to_path_buf()
    } else {
        let repository = PathBuf::from(env::var("CARGO_MANIFEST_DIR").unwrap())
            .join("../../../api/build/bin")
            .join(target.konan)
            .join("releaseShared");
        if repository.join(target.shared).exists() { repository } else { download(&target) }
    };
    let dir = dir.canonicalize().unwrap_or_else(|_| panic!("libmolap: no folder {}", dir.display()));
    let has_static = dir.join("libmolap.a").exists();
    let has_shared = dir.join(target.shared).exists();
    if has_static && !(prefer_shared && has_shared) && !msvc() {
        link_static(&dir);
    } else if has_shared {
        link_shared(&dir, &target);
    } else {
        panic!("libmolap: neither libmolap.a nor {} in {}", target.shared, dir.display());
    }
}

/// The static library, and the system libraries of Kotlin/Native's runtime (linkerKonanFlags of its konan.properties).
fn link_static(dir: &Path) {
    println!("cargo:rerun-if-changed={}", dir.join("libmolap.a").display());
    println!("cargo:rustc-link-search=native={}", dir.display());
    println!("cargo:rustc-link-lib=static=molap");
    match env::var("CARGO_CFG_TARGET_OS").unwrap().as_str() {
        "macos" => {
            println!("cargo:rustc-link-lib=dylib=c++");
            println!("cargo:rustc-link-lib=dylib=objc");
            println!("cargo:rustc-link-lib=framework=Foundation");
        }
        "linux" => {
            for lib in ["stdc++", "dl", "m", "pthread"] {
                println!("cargo:rustc-link-lib=dylib={lib}");
            }
            println!("cargo:rustc-link-arg=-Wl,--defsym,__cxa_demangle=Konan_cxa_demangle");
        }
        "windows" => {
            for lib in ["stdc++", "bcrypt", "winpthread"] {
                println!("cargo:rustc-link-lib=dylib={lib}");
            }
        }
        _ => {}
    }
}

/// The shared library, found at run time through an rpath (macOS, Linux) or beside the program (Windows).
fn link_shared(dir: &Path, target: &Target) {
    println!("cargo:rerun-if-changed={}", dir.join(target.shared).display());
    println!("cargo:lib_dir={}", dir.display());
    if env::var("CARGO_CFG_TARGET_OS").unwrap() == "windows" {
        // imported by name (raw-dylib with MSVC; MinGW's linker reads the DLL itself): molap.dll copied beside the
        // programs of the build (target/<profile>, three levels above OUT_DIR)
        if !msvc() {
            println!("cargo:rustc-link-search=native={}", dir.display());
            println!("cargo:rustc-link-lib=dylib=molap");
        }
        let out = PathBuf::from(env::var("OUT_DIR").unwrap());
        if let Some(profile) = out.ancestors().nth(3) {
            let _ = fs::copy(dir.join(target.shared), profile.join(target.shared));
        }
        return;
    }
    println!("cargo:rustc-link-search=native={}", dir.display());
    println!("cargo:rustc-link-lib=dylib=molap");
    // the install name of libmolap is @rpath/libmolap.dylib: the rpath for the targets of this crate (the crates that
    // depend on it add theirs in build.rs, from DEP_MOLAP_LIB_DIR)
    println!("cargo:rustc-link-arg=-Wl,-rpath,{}", dir.display());
}

/// The archive of the target pinned in libmolap.sha256, downloaded and checked, unpacked into OUT_DIR: its lib folder.
fn download(target: &Target) -> PathBuf {
    let manifest = PathBuf::from(env::var("CARGO_MANIFEST_DIR").unwrap());
    let sums = fs::read_to_string(manifest.join("libmolap.sha256")).expect("libmolap.sha256");
    let suffix = format!("-{}.tar.gz", target.platform);
    let (sum, file) = sums
        .lines()
        .filter_map(|line| line.split_once("  "))
        .find(|(_, file)| file.starts_with("libmolap-") && file.ends_with(&suffix))
        .unwrap_or_else(|| panic!("libmolap.sha256 lists no archive for {}", target.platform));
    let version = &file["libmolap-".len()..file.len() - suffix.len()];
    let out = PathBuf::from(env::var("OUT_DIR").unwrap());
    let unpacked = out.join(file.trim_end_matches(".tar.gz"));
    let lib = unpacked.join("lib");
    if lib.join("libmolap.a").exists() {
        return lib;
    }
    let base = env::var("MOLAP_DOWNLOAD_URL").unwrap_or_else(|_| format!("{DEFAULT_URL}/{version}"));
    let url = format!("{}/{file}", base.trim_end_matches('/'));
    let archive = out.join(file);
    let status = Command::new("curl")
        .args(["--fail", "--silent", "--show-error", "--location", "--retry", "3", "--max-time", "600", "--output"])
        .arg(&archive)
        .arg(&url)
        .status()
        .unwrap_or_else(|e| panic!("libmolap: curl could not run ({e}); set MOLAP_LIB_DIR to a folder of libmolap"));
    if !status.success() {
        panic!("libmolap: could not download {url}; set MOLAP_LIB_DIR to a folder of libmolap instead");
    }
    let bytes = fs::read(&archive).unwrap();
    let actual: String = Sha256::digest(&bytes).iter().map(|b| format!("{b:02x}")).collect();
    if actual != sum {
        let _ = fs::remove_file(&archive);
        panic!("libmolap: the SHA-256 of {file} is {actual}, not {sum} (libmolap.sha256)");
    }
    let status = Command::new("tar")
        .arg("-xzf")
        .arg(&archive)
        .arg("-C")
        .arg(&out)
        .status()
        .unwrap_or_else(|e| panic!("libmolap: tar could not run ({e})"));
    if !status.success() || !lib.join("libmolap.a").exists() {
        panic!("libmolap: could not unpack {file}");
    }
    let _ = fs::remove_file(&archive);
    lib
}
