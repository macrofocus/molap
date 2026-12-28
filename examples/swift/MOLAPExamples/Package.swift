// swift-tools-version: 6.0
// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The Swift examples of the MOLAP developer guide and website: each tagged region of Tests/MOLAPExamples/*.swift is shown there and run by
// `swift test`.
import PackageDescription

let package = Package(
    name: "MOLAPExamples",
    platforms: [.macOS(.v13)],
    dependencies: [
        .package(path: "../../../bindings/swift"),
    ],
    targets: [
        .testTarget(name: "MOLAPExamples", dependencies: [.product(name: "MOLAP", package: "swift")]),
    ]
)
