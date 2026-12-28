// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The common benchmark of benchmark/languages/README.md in Swift: MOLAP (the MOLAP package over libmolap)
// against Apple's TabularData, on the million rows of build/dataframe-benchmark/dataset.csv. Each operation: 2 warm-up
// runs, then 5 timed runs, the median; every result materialised and checked against MOLAP's. Writes
// benchmark/results/languages/swift-tabulardata.json.
//
//     swift run -c release            # from benchmark/languages/swift/MOLAPBenchmark
//     DATASET=… OUT=… swift run -c release
import Foundation
import MOLAP
import TabularData

typealias Tabular = TabularData.DataFrame

let warmup = 2
let runs = 5

/// The median wall-clock time of `f` in milliseconds (and its last result), after the warm-up runs.
func time<T>(_ f: () throws -> T) rethrows -> (ms: Double, result: T) {
    for _ in 0..<warmup { _ = try f() }
    var times: [Double] = []
    var last: T?
    for _ in 0..<runs {
        last = nil
        let start = DispatchTime.now().uptimeNanoseconds
        let r = try f()
        times.append(Double(DispatchTime.now().uptimeNanoseconds - start) / 1e6)
        last = r
    }
    times.sort()
    return (times[runs / 2], last!)
}

/// The CPU time of this process (user and system, all threads), in milliseconds.
func cpuMs() -> Double {
    var usage = rusage()
    getrusage(RUSAGE_SELF, &usage)
    let t = { (v: timeval) in Double(v.tv_sec) * 1000 + Double(v.tv_usec) / 1000 }
    return t(usage.ru_utime) + t(usage.ru_stime)
}

/// MOLAP's time, and its CPU time per run (over the warm-up and timed runs).
func molapTime<T>(_ f: () throws -> T) rethrows -> (ms: Double, cpu: Double, result: T) {
    let c0 = cpuMs()
    let (ms, r) = try time(f)
    return (ms, (cpuMs() - c0) / Double(warmup + runs), r)
}

func close(_ a: Double, _ b: Double, _ what: String) {
    precondition(abs(a - b) <= 1e-6 * max(abs(a), abs(b), 1), "\(what): MOLAP \(a), TabularData \(b)")
}

func shell(_ command: String, _ args: [String]) -> String {
    let p = Process()
    p.executableURL = URL(fileURLWithPath: command)
    p.arguments = args
    let pipe = Pipe()
    p.standardOutput = pipe
    p.standardError = pipe
    try? p.run()
    p.waitUntilExit()
    return String(decoding: pipe.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
        .trimmingCharacters(in: .whitespacesAndNewlines)
}

// MOLAP helpers
func molapSum(_ df: MOLAP.DataFrame, _ column: String) throws -> Double {
    try df.doubles(column).reduce(0) { $0 + ($1 ?? 0) }
}

func molapCat7(_ df: MOLAP.DataFrame, _ column: String) throws -> Double {
    try df.filter("category = 'cat-7'").doubles(column)[0]!
}

// TabularData helpers
func tabularSum(_ df: Tabular, _ column: String) -> Double {
    let c = df[column]
    var s = 0.0
    for v in c {
        switch v {
        case let d as Double: s += d
        case let i as Int: s += Double(i)
        default: break
        }
    }
    return s
}

func tabularCat7(_ df: Tabular, _ column: String) -> Double {
    let row = df.rows.first { $0["category", String.self] == "cat-7" }!
    switch row[column] {
    case let d as Double: return d
    case let i as Int: return Double(i)
    default: fatalError("no \(column) for cat-7")
    }
}

struct Row {
    let name: String
    let molap: Double
    let other: Double
    let cpu: Double
}

let root = URL(fileURLWithPath: #filePath)
    .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    .appendingPathComponent("../../../..").standardizedFileURL
let env = ProcessInfo.processInfo.environment
let dataset = env["DATASET"].map { URL(fileURLWithPath: $0) } ?? root.appendingPathComponent("build/dataframe-benchmark/dataset.csv")
precondition(FileManager.default.fileExists(atPath: dataset.path), "\(dataset.path) missing: python3 benchmark/languages/make_dataset.py")
let out = env["OUT"].map { URL(fileURLWithPath: $0) } ?? root.appendingPathComponent("benchmark/results/languages/swift-tabulardata.json")
let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("molap-bench-swift-\(getpid())")
try FileManager.default.createDirectory(at: tmp, withIntermediateDirectories: true)

nonisolated(unsafe) var rows: [Row] = []
func record(_ name: String, _ m: (ms: Double, cpu: Double), _ other: Double) {
    print(name.padding(toLength: 24, withPad: " ", startingAt: 0) + String(format: " MOLAP %9.2f ms (cpu %9.2f)   TabularData %9.2f ms", m.ms, m.cpu, other))
    rows.append(Row(name: name, molap: m.ms, other: other, cpu: m.cpu))
}

// Read CSV
let mRead = try molapTime { try MOLAP.DataFrame(csvFile: dataset.path) }
let md = mRead.result
let tRead = try time { try Tabular(contentsOfCSVFile: dataset) }
let td = tRead.result
precondition(md.height == 1_000_000 && td.rows.count == 1_000_000)
close(try molapSum(md, "value"), tabularSum(td, "value"), "Read CSV")
record("Read CSV", (mRead.ms, mRead.cpu), tRead.ms)

// Filter
do {
    let m = try molapTime { try md.filter("value > 0.5").collect() }
    let t = time { Tabular(td.filter(on: "value", Double.self) { $0! > 0.5 }) }
    precondition(m.result.height == t.result.rows.count)
    close(try molapSum(m.result, "qty"), tabularSum(t.result, "qty"), "Filter")
    record("Filter", (m.ms, m.cpu), t.ms)
}

// Computed column
do {
    let m = try molapTime { try md.withColumn("amount", "value * qty").collect() }
    let t = time {
        var df = td
        let value = df["value", Double.self]
        let qty = df["qty", Int.self]
        let amount = zip(value, qty).map { v, q -> Double? in
            guard let v, let q else { return nil }
            return v * Double(q)
        }
        df.append(column: Column(name: "amount", contents: amount))
        return df
    }
    close(try molapSum(m.result, "amount"), tabularSum(t.result, "amount"), "Computed column")
    record("Computed column", (m.ms, m.cpu), t.ms)
}

func checkIds(_ m: MOLAP.DataFrame, _ t: Tabular, _ what: String) throws {
    let ids = try m.column("id", as: Int.self)
    let tids = t["id", Int.self]
    for i in [0, 1, 500_000, 999_999] {
        precondition(ids[i] == tids[i], "\(what), row \(i): MOLAP \(String(describing: ids[i])), TabularData \(String(describing: tids[i]))")
    }
}

// Sort by value
do {
    let m = try molapTime { try md.sorted(by: "value").collect() }
    let t = time { td.sorted(on: "value", order: .ascending) }
    try checkIds(m.result, t.result, "Sort by value")
    record("Sort by value", (m.ms, m.cpu), t.ms)
}

// Sort by category (stable)
var tabularStable = true
do {
    let m = try molapTime { try md.sorted(by: "category").collect() }
    let t = time { td.sorted(on: "category", order: .ascending) }
    // TabularData's sort is not documented as stable: compare the ids, and if they differ check the order of the
    // categories only
    do {
        let ids = try m.result.column("id", as: Int.self)
        let tids = t.result["id", Int.self]
        tabularStable = [0, 1, 500_000, 999_999].allSatisfy { ids[$0] == tids[$0] }
    }
    let cats = try m.result.strings("category")
    let tcats = t.result["category", String.self]
    for i in [0, 1, 500_000, 999_999] { precondition(cats[i] == tcats[i], "Sort by category, row \(i)") }
    record("Sort by category", (m.ms, m.cpu), t.ms)
}

// Group by, sum
do {
    let m = try molapTime { try md.grouped(by: "category").agg("sum(value)").collect() }
    let t = time { td.grouped(by: "category").sums("value", Double.self) }
    precondition(m.result.height == 1000 && t.result.rows.count == 1000)
    let sumColumn = t.result.columns.map(\.name).first { $0 != "category" }!
    close(try molapSum(m.result, "value"), tabularSum(t.result, sumColumn), "Group by, sum")
    close(try molapCat7(m.result, "value"), tabularCat7(t.result, sumColumn), "Group by, sum (cat-7)")
    record("Group by, sum", (m.ms, m.cpu), t.ms)
}

// Group by, 3 aggregates
do {
    let m = try molapTime { try md.grouped(by: "category").agg("sum(value)", "mean(qty)", "count()").collect() }
    let t = time {
        // the three aggregates of one grouping: the groups come in the same order, their columns put side by side
        let groups = td.grouped(by: "category")
        var df = groups.sums("value", Double.self)
        let means = groups.aggregated(on: ColumnID("qty", Int.self), into: "mean qty") { (qty: DiscontiguousColumnSlice<Int>) -> Double in
            var s = 0, n = 0
            for q in qty { if let q { s += q; n += 1 } }
            return Double(s) / Double(n)
        }
        let counts = groups.counts()
        df.append(column: means["mean qty"])
        df.append(column: counts["count"])
        return df
    }
    precondition(m.result.height == t.result.rows.count)
    close(try molapSum(m.result, "count"), tabularSum(t.result, "count"), "Group by, 3 aggregates (count)")
    close(try molapCat7(m.result, "qty"), tabularCat7(t.result, "mean qty"), "Group by, 3 aggregates (mean qty of cat-7)")
    record("Group by, 3 aggregates", (m.ms, m.cpu), t.ms)
}

// Join
do {
    let names = (0..<1000).map { "cat-\($0)" }
    let regions = (0..<1000).map { "region-\($0 % 10)" }
    let weights = (0..<1000).map { Double($0) / 1000 }
    let mc = try MOLAP.DataFrame(["category": names, "region": regions, "weight": weights])
    var tc = Tabular()
    tc.append(column: Column(name: "category", contents: names))
    tc.append(column: Column(name: "region", contents: regions))
    tc.append(column: Column(name: "weight", contents: weights))
    let m = try molapTime { try md.joined(mc, on: "category").collect() }
    let t = time { td.joined(tc, on: "category", kind: .inner) }
    precondition(m.result.height == t.result.rows.count && m.result.width == t.result.columns.count)
    let weight = t.result.columns.map(\.name).first { $0.hasSuffix("weight") }!
    close(try molapSum(m.result, "weight"), tabularSum(t.result, weight), "Join")
    record("Join", (m.ms, m.cpu), t.ms)
}

// Filter, group by
do {
    let m = try molapTime { try md.filter("value > 0.5").grouped(by: "category").agg("sum(qty)").collect() }
    let t = time { Tabular(td.filter(on: "value", Double.self) { $0! > 0.5 }).grouped(by: "category").sums("qty", Int.self) }
    precondition(m.result.height == t.result.rows.count)
    let sumColumn = t.result.columns.map(\.name).first { $0 != "category" }!
    close(try molapSum(m.result, "qty"), tabularSum(t.result, sumColumn), "Filter, group by")
    close(try molapCat7(m.result, "qty"), tabularCat7(t.result, sumColumn), "Filter, group by (cat-7)")
    record("Filter, group by", (m.ms, m.cpu), t.ms)
}

// Unique: TabularData has no unique; the distinct values of the column as a Set
do {
    let m = try molapTime { try md.unique("category").selecting("category").collect() }
    let t = time { Set(td["category", String.self].compactMap { $0 }) }
    precondition(m.result.height == 1000 && t.result.count == 1000)
    let distinct = Set(try m.result.strings("category").compactMap { $0 })
    precondition(distinct == t.result)
    record("Unique", (m.ms, m.cpu), t.ms)
}

// Value counts
do {
    let m = try molapTime { try md.valueCounts("category").collect() }
    let t = time { td.grouped(by: "category").counts(order: .descending) }
    precondition(m.result.height == t.result.rows.count)
    close(try molapSum(m.result, "count"), tabularSum(t.result, "count"), "Value counts")
    close(try m.result.doubles("count")[0]!, Double(t.result["count", Int.self][0]!), "Value counts (most frequent)")
    record("Value counts", (m.ms, m.cpu), t.ms)
}

// Write CSV
do {
    let mf = tmp.appendingPathComponent("molap.csv")
    let tf = tmp.appendingPathComponent("tabular.csv")
    let m = try molapTime { try md.writeCSV(to: mf) }
    let t = try time { try td.writeCSV(to: tf) }
    func lines(_ url: URL) throws -> Int {
        try String(contentsOf: url, encoding: .utf8).split(separator: "\n", omittingEmptySubsequences: true).count
    }
    let (ml, tl) = (try lines(mf), try lines(tf))
    precondition(ml == 1_000_001 && tl == 1_000_001)
    record("Write CSV", (m.ms, m.cpu), t.ms)
}
try? FileManager.default.removeItem(at: tmp)

// the results
let cores = shell("/usr/sbin/sysctl", ["-n", "hw.ncpu"])
let machine = "\(shell("/usr/sbin/sysctl", ["-n", "machdep.cpu.brand_string"])), \(cores) cores, macOS \(shell("/usr/bin/sw_vers", ["-productVersion"]))"
let swiftVersion = shell("/usr/bin/xcrun", ["swift", "--version"]).components(separatedBy: "\n").first { $0.contains("Swift version") } ?? "Swift"
let stability = tabularStable
    ? "TabularData's sort by category kept the order of the rows of equal categories here."
    : "TabularData's sort is not stable (the rows of equal categories come in another order): its sort by category is checked by the categories only."
let notes = """
    \(swiftVersion), release build; MOLAP \(molapVersion) through its C library (libmolap, Kotlin/Native, macosArm64) \
    and the MOLAP Swift package; TabularData of macOS \(shell("/usr/bin/sw_vers", ["-productVersion"])) on its \
    defaults. Median of \(runs) runs after \(warmup) warm-ups, wall clock measured in Swift, the cost of crossing into \
    the C library included. Every result materialised (MOLAP's views with collect, TabularData's slices as frames) \
    and checked against MOLAP's: sizes, sums, the ids of sorted rows, the aggregates of one category, the lines \
    written. molap_cpu_ms is the CPU time of MOLAP's run (user and system over all threads): above its wall-clock \
    time where MOLAP works on several threads: reading and writing CSV, the group-bys, the join, the distinct values \
    and the value counts (from 131,072 rows), and the copying of its views into columns. \
    Computed column: TabularData has no expressions, the column is \
    computed in Swift and appended. Group by, 3 aggregates: sums, a mean aggregated in Swift and counts of one \
    grouping, side by side. Unique: TabularData has none, a Set of the column's values. \(stability) Checked apart: TabularData's filter takes about 1.8 s to give its slice and 2.9 s more to copy it into a frame; its sort by value about 16 s.
    """
let operations = rows.map {
    String(format: "    { \"name\": \"%@\", \"molap_ms\": %.2f, \"other_ms\": %.2f, \"molap_cpu_ms\": %.2f }", $0.name, $0.molap, $0.other, $0.cpu)
}
let date = shell("/bin/date", ["+%Y-%m-%d"])
let json = """
    {
      "language": "Swift",
      "library": "TabularData",
      "machine": "\(machine)",
      "date": "\(date)",
      "rows": 1000000,
      "title": "Swift: MOLAP vs TabularData",
      "source": "benchmark/languages/swift/MOLAPBenchmark (swift run -c release)",
      "notes": "\(notes.replacingOccurrences(of: "\"", with: "\\\""))",
      "operations": [
    \(operations.joined(separator: ",\n"))
      ]
    }

    """
try json.write(to: out, atomically: true, encoding: .utf8)
print("written \(out.path)")
