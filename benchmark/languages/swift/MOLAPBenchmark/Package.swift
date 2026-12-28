// swift-tools-version: 6.0
// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The common benchmark of benchmark/languages/README.md in Swift: MOLAP (the MOLAP package over libmolap)
// against Apple's TabularData. `swift run -c release` writes benchmark/results/languages/swift-tabulardata.json.
import PackageDescription

let package = Package(
    name: "MOLAPBenchmark",
    platforms: [.macOS(.v13)],
    dependencies: [
        .package(path: "../../../../bindings/swift"),
    ],
    targets: [
        .executableTarget(name: "MOLAPBenchmark", dependencies: [.product(name: "MOLAP", package: "swift")]),
    ]
)
