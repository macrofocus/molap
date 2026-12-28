// swift-tools-version: 6.0
// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// MOLAP in Swift: a binding over the C library of MOLAP (api/include/molap.h), the module CMOLAP. libmolap is:
//   - MOLAP_XCFRAMEWORK, if set: the path, relative to this package, of a molap.xcframework (to try one before it is
//     uploaded: unzip libmolap-<version>-macos.xcframework.zip of api/build/libmolap here);
//   - MOLAP_LIB_DIR (its folder), or MOLAP_LIB (its path), or the shared library built in the repository for this
//     machine (./gradlew :molap-api:linkReleaseSharedMacosArm64 -PnativeEnabled=true, or LinuxX64, LinuxArm64),
//     linked with unsafeFlags: for working in the repository only, as SwiftPM refuses them in a dependency;
//   - else, in a package that depends on this one, the XCFramework of macOS pinned below (the static library, its
//     header and module map), downloaded by SwiftPM from www.molap.org and checked against its checksum.
// bindings/release-libmolap.sh writes libmolapVersion and libmolapChecksum.
import Foundation
import PackageDescription

let libmolapVersion = "2026.0.21"
let libmolapChecksum = "ed6c2e4e7df7a855525a67b9679209821e25b81a13715e9fe6579627bb4017a9"

let environment = Context.environment

/// The folder of a local libmolap, if there is one.
let localDirectory: String? = {
    if let dir = environment["MOLAP_LIB_DIR"] { return dir }
    if let lib = environment["MOLAP_LIB"] { return (lib as NSString).deletingLastPathComponent }
    #if os(macOS)
    let (target, file) = ("macosArm64", "libmolap.dylib")
    #elseif arch(arm64)
    let (target, file) = ("linuxArm64", "libmolap.so")
    #else
    let (target, file) = ("linuxX64", "libmolap.so")
    #endif
    let dir = Context.packageDirectory + "/../../api/build/bin/\(target)/releaseShared"
    return FileManager.default.fileExists(atPath: dir + "/" + file) ? dir : nil
}()

let library: Target
let linkerSettings: [LinkerSetting]
if let xcframework = environment["MOLAP_XCFRAMEWORK"] {
    library = .binaryTarget(name: "CMOLAP", path: xcframework)
    linkerSettings = [.linkedLibrary("c++"), .linkedLibrary("objc"), .linkedFramework("Foundation")]
} else if let dir = localDirectory {
    library = .systemLibrary(name: "CMOLAP", path: "Sources/CMOLAP")
    #if os(macOS)
    let file = "libmolap.dylib"
    #else
    let file = "libmolap.so"
    #endif
    // by its path: -lmolap would find the static library SwiftPM makes of this target (libMOLAP.a) on a
    // case-insensitive file system
    linkerSettings = [.unsafeFlags([dir + "/" + file, "-Xlinker", "-rpath", "-Xlinker", dir])]
} else {
    library = .binaryTarget(
        name: "CMOLAP",
        url: "https://www.molap.org/installers/libmolap/\(libmolapVersion)/libmolap-\(libmolapVersion)-macos.xcframework.zip",
        checksum: libmolapChecksum
    )
    // the system libraries of Kotlin/Native's runtime (linkerKonanFlags.macos_arm64 of its konan.properties)
    linkerSettings = [.linkedLibrary("c++"), .linkedLibrary("objc"), .linkedFramework("Foundation")]
}

let package = Package(
    name: "MOLAP",
    platforms: [.macOS(.v13)],
    products: [
        .library(name: "MOLAP", targets: ["MOLAP"]),
    ],
    targets: [
        library,
        .target(name: "MOLAP", dependencies: ["CMOLAP"], linkerSettings: linkerSettings),
        .testTarget(name: "MOLAPTests", dependencies: ["MOLAP"]),
    ]
)
