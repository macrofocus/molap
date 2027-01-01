## Submission

This is the first submission of molap, the R binding of MOLAP (<https://www.molap.org>), a data frame library
written in Kotlin and compiled to native code with Kotlin/Native. The package is a small C shim (`src/molap.c`) over
the C library of MOLAP, libmolap.

## Pre-compiled library

libmolap cannot be compiled at installation: its sources are Kotlin, and the Kotlin/Native compiler that builds them
is not available on CRAN's machines. Following the policy ("Only as a last resort and with the agreement of the CRAN
team should a package download pre-compiled software"), we ask for that agreement. `configure`:

* first uses a libmolap already installed (`MOLAP_LIB` and `MOLAP_INCLUDE`, or pkg-config);
* else downloads the static library of the platform (macOS arm64, Linux x86_64 and aarch64, Windows x86_64) over
  https from <https://www.molap.org/installers/libmolap/>, at the fixed version named in `tools/libmolap.sha256`,
  checks its SHA-256 against that file, and links it statically; on Windows, it installs the DLL with the package
  (`libs/x64/libmolap.dll`): the static library is an object of some 52,000 sections, more than GNU ld reads. The policy
  asks for static libraries on Windows too: to be settled before a submission;
* fails with an informative message if neither is possible.

The download is 7.1 to 10.5 MB per platform (a timeout of at least 600 s is set). Nothing is written outside the package's
build directory, which `cleanup` empties.

## Threads

MOLAP runs operations on a thread per processor. Under `R CMD check` (`_R_CHECK_LIMIT_CORES_`), `.onLoad` limits it
to two threads (`MOLAP_NUM_THREADS`); the tests set the same limit.

## R CMD check results

0 errors | 1 warning | 1 note

* NOTE: new submission.
* WARNING, checking compiled code: `_Exit`, `abort`, `stderr` and `stdout` are found in `libmolap.a`. They belong to
  the runtime of Kotlin/Native compiled into libmolap, which uses them only on a fatal error of the runtime itself
  (out of memory, an internal inconsistency). The functions the package calls catch every exception of MOLAP and
  return it as an error message, which the package raises as an R error with `Rf_error`; nothing of the package
  writes to `stdout` or `stderr`.

## Test environments

* local macOS 26 (arm64), R 4.6.2, libmolap downloaded and checked as on CRAN
* GitHub runners (2027-01-01): Windows x86_64 (R-devel and 4.6.2), Ubuntu 24.04 x86_64 (R-devel) and aarch64 (4.6.2)
* TODO: win-builder
