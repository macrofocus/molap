MOLAP
=====

MOLAP is a data frame library for Kotlin Multiplatform, by [Macrofocus GmbH](https://www.macrofocus.com/). A frame is a
table of values addressed by a row key and a column key, and most operations return *views*: they read from the frames
they were made of, and follow them when they change. A *column store* keeps each column in a typed array.

- CSV, JSON and Parquet in and out, with modules for Arrow, Excel, GeoJSON, Shapefile, networks (GraphML, GEXF, Pajek, GML), rasters and databases (JDBC);
- filters, sorts, group-bys, joins, pivots, computed columns, statistics, time series and SQL;
- geometry columns and spatial operations, computed with [KTS](https://github.com/macrofocus/kts).

**Website: [www.molap.org](https://www.molap.org/)**, with the [developer guide](https://www.molap.org/documentation/),
the [API reference](https://www.molap.org/documentation/api/), [examples](https://www.molap.org/examples/) and
[benchmarks](https://www.molap.org/benchmarks/).

It is written in common code, for the JVM, JavaScript, WebAssembly and native targets. Its C library has bindings for
Python ([`molap`](https://pypi.org/project/molap/) on PyPI: `pip install molap`), C#
([`Molap`](https://www.nuget.org/packages/Molap) on NuGet: `dotnet add package Molap`), Rust
([`molap`](https://crates.io/crates/molap) on crates.io: `cargo add molap`), R, installed from this repository
(`remotes::install_github("macrofocus/molap", subdir = "bindings/r")`), and Dart, Elixir and Swift, built from this
repository (`bindings/`) as they are not on their registries yet. For JavaScript and TypeScript, the package [`@macrofocus/molap`](https://www.npmjs.com/package/@macrofocus/molap) is on npm.

```kotlin
val sales = DataFrame.readCsv(csv)
val unitsByRegion = sales.groupBy("region").sum("units")
```

## Installation

MOLAP is on the Maven repository of Macrofocus, <https://maven.macrofocus.com/releases>, group `org.molap`. Of its versions,
Maven Central has only 2027.0.0, the pre-release of 2027.1.0. On the JVM it needs Java 17 or later.

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.macrofocus.com/releases")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("org.molap:molap:2027.1.0")
            implementation("org.molap:molap-csv:2027.1.0")
        }
    }
}
```

Maven does not read Gradle's module metadata: name the JVM artifacts there, `molap-jvm` and `molap-csv-jvm`.
[The modules](https://www.molap.org/documentation/modules/) lists the others, with their platforms and the two that
depend on a library under the LGPL.

## Building

```shell
git clone https://github.com/macrofocus/molap.git
cd molap
./gradlew :molap:jvmTest            # the core's tests, on the JVM
./gradlew publishToMavenLocal       # ~/.m2/repository/org/molap
```

You need a JDK, version 17 or later. The core is in `core/`, and each module in a folder of its own.
[CONTRIBUTING.md](CONTRIBUTING.md) has the other tests, and what to know before a pull request.

For the maintainers: `./publish.sh` publishes every module to maven.macrofocus.com in the version of
`gradle.properties`, which `./bump-version.sh` changes.

## Versions and compatibility

MOLAP uses calendar versions, `YYYY.R.patch`: the year, the number of the release within that year, starting at 1, and
the number of the patch. `2027.2.0` is the second release of 2027, and `2027.2.1` its first patch. They are not semantic
versions. `2027.0.0` was the pre-release of `2027.1.0`.

- **During 2027**, the API may still change in a feature release (`2027.2.0`, `2027.3.0`, …). The release notes list
  every breaking change. Patches only fix.
- **From 2028**, breaking changes come only in the first release of a year (`2028.1.0`).

npm and Cargo read `^2027.1.0` as any later version of 2027. To receive only the patches of a release, write
`~2027.1.0`.

## Licence

MOLAP is under the [Apache License 2.0](LICENSE). Copyright 2010-2026 [Macrofocus GmbH](https://www.macrofocus.com/). It
was created by Luc Girardin. The parts written by others are listed, with their licences, in [NOTICE](NOTICE) and
[THIRD-PARTY-NOTICES.txt](THIRD-PARTY-NOTICES.txt).
