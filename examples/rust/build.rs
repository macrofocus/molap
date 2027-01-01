// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

//! The rpath to a shared libmolap (one built in this repository), whose install name is @rpath/libmolap.dylib: molap-sys
//! gives its directory to the crates that depend on it directly. None when it links the static library, or on Windows.
fn main() {
    let windows = std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows");
    if let (Ok(dir), false) = (std::env::var("DEP_MOLAP_LIB_DIR"), windows) {
        println!("cargo:rustc-link-arg=-Wl,-rpath,{dir}");
    }
}
