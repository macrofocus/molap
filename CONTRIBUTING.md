Contributing to MOLAP
=====================

Bug reports, questions and pull requests are welcome. MOLAP is maintained by a small team at
[Macrofocus GmbH](https://www.macrofocus.com/), so an answer may take a few days.

- **A security problem**: do not open an issue. See [SECURITY.md](SECURITY.md).
- **A bug or a question**: open an [issue](https://github.com/macrofocus/molap/issues). For a bug, give the version of
  MOLAP, the target (JVM, JavaScript, WebAssembly, native) or the language of the binding, a few lines of code with
  their data, and what you expected.
- **A larger change**, such as a new operation, format or module: open an issue first, so that we agree on it before you
  spend time on it.

## Building and testing

You need a JDK, version 17 or later. Run the tests by name rather than `./gradlew build`, which takes much longer. The
JVM tests of the core are the first check:

```shell
./gradlew :molap:jvmTest
./gradlew :molap:jvmTest --tests '*Join*'
```

Then those that your change can affect:

| Command | What it tests |
|---|---|
| `./gradlew :molap-csv:jvmTest` | A module, here the CSV one |
| `./gradlew :molap:wasmJsNodeTest` | The core on WebAssembly |
| `./gradlew :molap:jsBrowserTest` | The core on JavaScript, in Chrome |
| `./gradlew :molap:linuxX64Test -PnativeEnabled=true` | The core natively, on Linux; `macosArm64Test` on a Mac with Apple silicon |
| `./gradlew :molap-examples-kotlin:test` | The Kotlin examples of the documentation |

- The native targets are off by default. If you change an `expect` declaration, or code in `nativeMain`, compile them
  with `-PnativeEnabled=true`.
- Some tests compare MOLAP with DuckDB, pyarrow, zstd, lz4 or Brotli. Without the tool they are skipped, so install it
  before you change what they test.
- A test in `commonTest` runs on every target, so prefer it to one in `jvmTest`. A bug fix comes with a test that fails
  without it.
- There is no continuous integration yet: say in the pull request what you ran, and on which system. We run the rest.

**Benchmarks** are tests that run only when asked, usually with a number of rows. A change made for speed comes with its
figures, before and after:

```shell
MOLAP_BENCHMARK=1000000 ./gradlew :molap:jvmTest --tests '*ColumnStoreBenchmark*'
```

**Bindings** (`bindings/`) call the C library of `molap-api`, which has to be built first, for example with
`./gradlew :molap-api:linkReleaseSharedMacosArm64 -PnativeEnabled=true` (or `LinuxX64`, `LinuxArm64`, `MingwX64`). Each
has its own tests, run with the tools of its language.

## Code

- The [official Kotlin style](https://kotlinlang.org/docs/coding-conventions.html).
- Common code first: platform code only where the common library is not enough, and then for every target of the module.
- An operation on a frame returns a _view_: it reads from its source and follows it when it changes, and copies no rows.
  If yours has to copy, its documentation says so.
- Every new public declaration has a KDoc comment. Keep public only what users need.
- No new dependency without an issue about it, above all in the core.
- [Versions and compatibility](README.md#versions-and-compatibility) says which releases may break the API. Point out a
  breaking change in the pull request.

**Documentation.** The code of the guide and of the website is not in the text but in `examples/`, where it runs as
tests. Change it there.

## Licence and sign-off

MOLAP is under the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0). Your contribution is under the same
licence, and you keep your copyright. There is no contributor licence agreement to sign.

Instead, sign off each commit, which `git commit -s` does:

```
Signed-off-by: Your Name <you@example.com>
```

By this line you certify the [Developer Certificate of Origin](https://developercertificate.org/): in short, that you
wrote the change or have the right to submit it under this licence. The name and address stay public in the history.

**Headers.** A new source file starts with a copyright line, yours or that of your employer, and the licence:

```kotlin
/*
 * Copyright (c) 2027 Your Name
 * SPDX-License-Identifier: Apache-2.0
 */
```

**Code from elsewhere**, translated to Kotlin or not. Say in the pull request where it comes from and under which licence.

- We can take code under the Apache, MIT or BSD licences. We cannot take code under the GPL, the LGPL or the EPL. This
  includes OpenJDK and its documentation. Code of JTS or KTS comes under their other licence, the EDL. For any other
  licence, ask in an issue first.
- The file keeps the original copyright and licence, and says that it was modified.
- Apache code is credited in `NOTICE`. The full notice of other code goes to `THIRD-PARTY-NOTICES.txt`. Then run
  `bindings/notices.sh`, which copies both to the bindings.
- Test data needs a known origin and a licence that allows us to redistribute it.
