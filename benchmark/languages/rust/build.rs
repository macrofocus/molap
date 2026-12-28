// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

//! The rpath to a shared libmolap, whose install name is @rpath/libmolap.dylib: molap-sys finds the library and gives
//! its directory to the crates that depend on it directly (DEP_MOLAP_LIB_DIR); none when it links the static library.
fn main() {
    let windows = std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows");
    if let (Ok(dir), false) = (std::env::var("DEP_MOLAP_LIB_DIR"), windows) {
        println!("cargo:rustc-link-arg=-Wl,-rpath,{dir}");
    }
}
