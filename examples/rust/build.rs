// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

//! The rpath to libmolap, whose install name is @rpath/libmolap.dylib: molap-sys finds the library (MOLAP_LIB_DIR,
//! MOLAP_LIB or the one built in this repository) and gives its directory to the crates that depend on it directly.
fn main() {
    let dir = std::env::var("DEP_MOLAP_LIB_DIR").expect("DEP_MOLAP_LIB_DIR, from molap-sys");
    println!("cargo:rustc-link-arg=-Wl,-rpath,{dir}");
}
