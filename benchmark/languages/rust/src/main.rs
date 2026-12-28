// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

//! The common benchmark of benchmark/languages/README.md in Rust: MOLAP (the molap crate over libmolap) against
//! Polars, on the million rows of build/dataframe-benchmark/dataset.csv. Each operation: 2 warm-up runs, then 5 timed
//! runs, the median; every result materialised and checked against MOLAP's. Writes
//! benchmark/results/languages/rust-polars.json.
//!
//!     cargo run --release            # from benchmark/languages/rust
//!     DATASET=… OUT=… cargo run --release
use molap::{DataFrame as Molap, JoinArgs as MolapJoin};
use polars::prelude::*;
use std::path::{Path, PathBuf};
use std::time::Instant;

const WARMUP: usize = 2;
const RUNS: usize = 5;

/// The median wall-clock time of [f] in milliseconds (and its last result), after the warm-up runs.
fn time<T>(mut f: impl FnMut() -> T) -> (f64, T) {
    for _ in 0..WARMUP {
        drop(f());
    }
    let mut times = Vec::with_capacity(RUNS);
    let mut last = None;
    for _ in 0..RUNS {
        drop(last.take());
        let start = Instant::now();
        let r = f();
        times.push(start.elapsed().as_secs_f64() * 1000.0);
        last = Some(r);
    }
    times.sort_by(|a, b| a.partial_cmp(b).unwrap());
    (times[RUNS / 2], last.unwrap())
}

/// The CPU time of this process (user + system), in milliseconds: to tell how many cores an operation used.
fn cpu_ms() -> f64 {
    let mut usage = std::mem::MaybeUninit::<libc_rusage>::zeroed();
    // SAFETY: getrusage fills the struct.
    unsafe { getrusage(0, usage.as_mut_ptr()) };
    let u = unsafe { usage.assume_init() };
    (u.utime_sec as f64 + u.stime_sec as f64) * 1000.0 + (u.utime_usec as f64 + u.stime_usec as f64) / 1000.0
}

#[repr(C)]
struct libc_rusage {
    utime_sec: i64,
    utime_usec: i32,
    stime_sec: i64,
    stime_usec: i32,
    rest: [i64; 14],
}

unsafe extern "C" {
    fn getrusage(who: i32, usage: *mut libc_rusage) -> i32;
}

fn close(a: f64, b: f64, what: &str) {
    assert!((a - b).abs() <= 1e-6 * a.abs().max(b.abs()).max(1.0), "{what}: MOLAP {a}, Polars {b}");
}

fn molap_sum(df: &Molap, column: &str) -> f64 {
    df.column_f64(column).unwrap().into_iter().flatten().sum()
}

fn polars_sum(df: &polars::prelude::DataFrame, column: &str) -> f64 {
    df.column(column).unwrap().as_materialized_series().cast(&DataType::Float64).unwrap().f64().unwrap().sum().unwrap()
}

fn polars_str(df: &polars::prelude::DataFrame, column: &str, row: usize) -> String {
    df.column(column).unwrap().str().unwrap().get(row).unwrap().to_string()
}

fn molap_str(df: &Molap, column: &str, row: usize) -> String {
    df.column_str(column).unwrap()[row].clone().unwrap()
}

/// The sum of the column [value] in the row of [category] "cat-7".
fn molap_cat7(df: &Molap, value: &str) -> f64 {
    let f = df.filter("category = 'cat-7'").unwrap();
    f.column_f64(value).unwrap()[0].unwrap()
}

fn polars_cat7(df: &polars::prelude::DataFrame, value: &str) -> f64 {
    let f = df.clone().lazy().filter(col("category").eq(lit("cat-7"))).collect().unwrap();
    f.column(value).unwrap().as_materialized_series().cast(&DataType::Float64).unwrap().f64().unwrap().get(0).unwrap()
}

struct Row {
    name: &'static str,
    molap_ms: f64,
    other_ms: f64,
    molap_cpu_ms: f64,
}

fn repo_root() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("../../..").canonicalize().unwrap()
}

fn polars_version() -> String {
    let lock = std::fs::read_to_string(Path::new(env!("CARGO_MANIFEST_DIR")).join("Cargo.lock")).unwrap_or_default();
    let mut lines = lock.lines();
    while let Some(l) = lines.next() {
        if l == "name = \"polars\"" {
            return lines.next().unwrap_or("").trim_start_matches("version = ").trim_matches('"').to_string();
        }
    }
    "?".into()
}

fn command(cmd: &str, args: &[&str]) -> String {
    std::process::Command::new(cmd)
        .args(args)
        .output()
        .map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string())
        .unwrap_or_default()
}

fn main() {
    let root = repo_root();
    let dataset = std::env::var("DATASET")
        .map(PathBuf::from)
        .unwrap_or_else(|_| root.join("build/dataframe-benchmark/dataset.csv"));
    assert!(dataset.exists(), "{} missing: python3 benchmark/languages/make_dataset.py", dataset.display());
    let out = std::env::var("OUT")
        .map(PathBuf::from)
        .unwrap_or_else(|_| root.join("benchmark/results/languages/rust-polars.json"));
    let tmp = std::env::temp_dir().join(format!("molap-bench-rust-{}", std::process::id()));
    std::fs::create_dir_all(&tmp).unwrap();

    let mut rows = Vec::new();
    let mut record = |name: &'static str, molap: (f64, f64), other: f64| {
        println!("{name:<24} MOLAP {:>9.2} ms (cpu {:>9.2})   Polars {other:>9.2} ms", molap.0, molap.1);
        rows.push(Row { name, molap_ms: molap.0, other_ms: other, molap_cpu_ms: molap.1 });
    };
    // MOLAP's time, and the CPU time per run (median wall clock; CPU over all timed and warm-up runs / their number)
    macro_rules! molap_time {
        ($f:expr) => {{
            let c0 = cpu_ms();
            let (ms, r) = time($f);
            let cpu = (cpu_ms() - c0) / (WARMUP + RUNS) as f64;
            ((ms, cpu), r)
        }};
    }

    // Read CSV
    let (m, md) = molap_time!(|| Molap::read_csv(&dataset).unwrap());
    let (p, pd) = time(|| {
        CsvReadOptions::default()
            .with_has_header(true)
            .try_into_reader_with_file_path(Some(dataset.clone()))
            .unwrap()
            .finish()
            .unwrap()
    });
    assert_eq!(md.shape(), (1_000_000, 4));
    assert_eq!(pd.shape(), md.shape());
    close(molap_sum(&md, "value"), polars_sum(&pd, "value"), "Read CSV");
    record("Read CSV", m, p);

    // Filter
    let (m, mr) = molap_time!(|| md.filter("value > 0.5").unwrap().collect().unwrap());
    let (p, pr) = time(|| pd.clone().lazy().filter(col("value").gt(lit(0.5))).collect().unwrap());
    assert_eq!(mr.height(), pr.height());
    close(molap_sum(&mr, "qty"), polars_sum(&pr, "qty"), "Filter");
    record("Filter", m, p);

    // Computed column
    let (m, mr) = molap_time!(|| md.with_column("amount", "value * qty").unwrap().collect().unwrap());
    let (p, pr) =
        time(|| pd.clone().lazy().with_column((col("value") * col("qty")).alias("amount")).collect().unwrap());
    assert_eq!(mr.width(), 5);
    close(molap_sum(&mr, "amount"), polars_sum(&pr, "amount"), "Computed column");
    record("Computed column", m, p);

    // Sort by value
    let (m, mr) = molap_time!(|| md.sort(["value"], &[]).unwrap().collect().unwrap());
    let (p, pr) = time(|| pd.sort(["value"], SortMultipleOptions::default()).unwrap());
    let ids_m = mr.column_i64("id").unwrap();
    let ids_p = pr.column("id").unwrap().as_materialized_series().cast(&DataType::Int64).unwrap();
    let ids_p = ids_p.i64().unwrap();
    for i in [0, 1, 500_000, 999_999] {
        assert_eq!(ids_m[i], ids_p.get(i), "Sort by value, row {i}");
    }
    record("Sort by value", m, p);

    // Sort by category (stable)
    let (m, mr) = molap_time!(|| md.sort(["category"], &[]).unwrap().collect().unwrap());
    let (p, pr) = time(|| pd.sort(["category"], SortMultipleOptions::default().with_maintain_order(true)).unwrap());
    let ids_m = mr.column_i64("id").unwrap();
    let ids_p = pr.column("id").unwrap().as_materialized_series().cast(&DataType::Int64).unwrap();
    let ids_p = ids_p.i64().unwrap();
    for i in [0, 1, 500_000, 999_999] {
        assert_eq!(ids_m[i], ids_p.get(i), "Sort by category, row {i}");
    }
    assert_eq!(molap_str(&mr, "category", 0), polars_str(&pr, "category", 0));
    record("Sort by category", m, p);

    // Group by, sum
    let (m, mr) = molap_time!(|| md.group_by(["category"]).agg(["sum(value)"]).unwrap().collect().unwrap());
    let (p, pr) = time(|| pd.clone().lazy().group_by([col("category")]).agg([col("value").sum()]).collect().unwrap());
    assert_eq!((mr.height(), pr.height()), (1000, 1000));
    close(molap_sum(&mr, "value"), polars_sum(&pr, "value"), "Group by, sum");
    close(molap_cat7(&mr, "value"), polars_cat7(&pr, "value"), "Group by, sum (cat-7)");
    record("Group by, sum", m, p);

    // Group by, 3 aggregates
    let (m, mr) = molap_time!(|| md
        .group_by(["category"])
        .agg(["sum(value)", "mean(qty)", "count()"])
        .unwrap()
        .collect()
        .unwrap());
    let (p, pr) = time(|| {
        pd.clone()
            .lazy()
            .group_by([col("category")])
            .agg([col("value").sum(), col("qty").mean(), len().alias("count")])
            .collect()
            .unwrap()
    });
    assert_eq!(mr.height(), pr.height());
    close(molap_sum(&mr, "count"), polars_sum(&pr, "count"), "Group by, 3 aggregates (count)");
    close(molap_cat7(&mr, "qty"), polars_cat7(&pr, "qty"), "Group by, 3 aggregates (mean qty of cat-7)");
    record("Group by, 3 aggregates", m, p);

    // Join
    let n = 1000;
    let names: Vec<String> = (0..n).map(|i| format!("cat-{i}")).collect();
    let regions: Vec<String> = (0..n).map(|i| format!("region-{}", i % 10)).collect();
    let weights: Vec<f64> = (0..n).map(|i| i as f64 / 1000.0).collect();
    let mc = molap::df!("category" => names.clone(), "region" => regions.clone(), "weight" => weights.clone()).unwrap();
    let pc = polars::df!("category" => names, "region" => regions, "weight" => weights).unwrap();
    let (m, mr) = molap_time!(|| md.join(&mc, MolapJoin::new(["category"])).unwrap().collect().unwrap());
    let (p, pr) = time(|| {
        pd.clone()
            .lazy()
            .join(pc.clone().lazy(), [col("category")], [col("category")], JoinArgs::new(JoinType::Inner))
            .collect()
            .unwrap()
    });
    assert_eq!((mr.height(), mr.width()), (pr.height(), pr.width()));
    close(molap_sum(&mr, "weight"), polars_sum(&pr, "weight"), "Join");
    record("Join", m, p);

    // Filter, group by
    let (m, mr) = molap_time!(|| md
        .filter("value > 0.5")
        .unwrap()
        .group_by(["category"])
        .agg(["sum(qty)"])
        .unwrap()
        .collect()
        .unwrap());
    let (p, pr) = time(|| {
        pd.clone()
            .lazy()
            .filter(col("value").gt(lit(0.5)))
            .group_by([col("category")])
            .agg([col("qty").sum()])
            .collect()
            .unwrap()
    });
    assert_eq!(mr.height(), pr.height());
    close(molap_sum(&mr, "qty"), polars_sum(&pr, "qty"), "Filter, group by");
    close(molap_cat7(&mr, "qty"), polars_cat7(&pr, "qty"), "Filter, group by (cat-7)");
    record("Filter, group by", m, p);

    // Unique
    let (m, mr) = molap_time!(|| md.unique(["category"]).unwrap().select(["category"]).unwrap().collect().unwrap());
    let (p, pr) = time(|| pd.column("category").unwrap().as_materialized_series().unique().unwrap());
    assert_eq!((mr.height(), pr.len()), (1000, 1000));
    record("Unique", m, p);

    // Value counts
    let (m, mr) = molap_time!(|| md.value_counts("category").unwrap().collect().unwrap());
    let (p, pr) = time(|| {
        pd.column("category").unwrap().as_materialized_series().value_counts(true, true, "count".into(), false).unwrap()
    });
    assert_eq!(mr.height(), pr.height());
    close(molap_sum(&mr, "count"), polars_sum(&pr, "count"), "Value counts");
    close(
        mr.column_f64("count").unwrap()[0].unwrap(),
        pr.column("count")
            .unwrap()
            .as_materialized_series()
            .cast(&DataType::Float64)
            .unwrap()
            .f64()
            .unwrap()
            .get(0)
            .unwrap(),
        "Value counts (most frequent)",
    );
    record("Value counts", m, p);

    // Write CSV
    let (mf, pf) = (tmp.join("molap.csv"), tmp.join("polars.csv"));
    let (m, _) = molap_time!(|| md.write_csv(&mf).unwrap());
    let (p, _) = time(|| {
        let mut file = std::fs::File::create(&pf).unwrap();
        CsvWriter::new(&mut file).finish(&mut pd.clone()).unwrap();
    });
    let lines = |f: &Path| std::fs::read_to_string(f).unwrap().lines().count();
    assert_eq!(lines(&mf), 1_000_001);
    assert_eq!(lines(&pf), 1_000_001);
    record("Write CSV", m, p);
    std::fs::remove_dir_all(&tmp).unwrap();

    // the results
    let cores = std::thread::available_parallelism().map_or(0, |n| n.get());
    let target = std::env::var("MOLAP_BENCHMARK_TARGET").unwrap_or_else(|_| "macosArm64".into());
    let machine = std::env::var("MOLAP_BENCHMARK_MACHINE").unwrap_or_else(|_| {
        format!(
            "{}, {cores} cores, macOS {}",
            command("sysctl", &["-n", "machdep.cpu.brand_string"]),
            command("sw_vers", &["-productVersion"])
        )
    });
    let rustc = command("rustc", &["--version"]);
    let operations: Vec<String> = rows
        .iter()
        .map(|r| {
            format!(
                "    {{ \"name\": \"{}\", \"molap_ms\": {:.2}, \"other_ms\": {:.2}, \"molap_cpu_ms\": {:.2} }}",
                r.name, r.molap_ms, r.other_ms, r.molap_cpu_ms
            )
        })
        .collect();
    let notes = format!(
        "{rustc} (release, thin LTO); MOLAP {} through its C library (libmolap, Kotlin/Native, {target}) and the molap \
         crate; Polars {} (crate, features lazy and csv) on its defaults, all {cores} cores. Median of {RUNS} runs after \
         {WARMUP} warm-ups, wall clock measured in Rust, the cost of crossing into the C library included. Every result \
         materialised (MOLAP's views with collect, Polars' lazy frames collected) and checked against MOLAP's: sizes, sums, \
         the ids of sorted rows, the aggregates of one category. molap_cpu_ms is the CPU time of MOLAP's run (user and \
         system over all threads): above its wall-clock time where MOLAP works on several threads: reading and writing CSV, the group-bys, the \
         join, the distinct values and the value counts (from 131,072 rows), and the copying of its views into columns. Unique: MOLAP's \
         distinct rows of category, then the column; Polars' unique of the column.",
        molap::version(),
        polars_version()
    );
    let json = format!(
        "{{\n  \"language\": \"Rust\",\n  \"library\": \"Polars\",\n  \"machine\": \"{machine}\",\n  \"date\": \"{}\",\n  \
         \"rows\": 1000000,\n  \"title\": \"Rust: MOLAP vs Polars\",\n  \"source\": \"benchmark/languages/rust (cargo run \
         --release)\",\n  \"notes\": \"{}\",\n  \"operations\": [\n{}\n  ]\n}}\n",
        command("date", &["+%Y-%m-%d"]),
        notes.replace('"', "\\\""),
        operations.join(",\n")
    );
    std::fs::write(&out, json).unwrap();
    println!("written {}", out.display());
}
