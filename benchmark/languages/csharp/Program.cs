// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// MOLAP (the C# binding over libmolap) against Microsoft.Data.Analysis, as benchmark/languages/README.md says:
// the twelve operations on build/dataframe-benchmark/dataset.csv, each result materialised and checked against MOLAP's,
// the median of 5 runs after 2 warm-ups, written to benchmark/results/languages/csharp-microsoft-data-analysis.json.
//
//   cd benchmark/languages/csharp && dotnet run -c Release            (MOLAP_LIB to use another libmolap)
using System.Diagnostics;
using System.Globalization;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Text.Json;
using Molap;
using MDA = Microsoft.Data.Analysis;

const int Warmup = 2;
const int Runs = 5;
const int Categories = 1000;

var root = FindRoot();
var dataset = Path.Combine(root, "build", "dataframe-benchmark", "dataset.csv");
if (!File.Exists(dataset))
{
    Console.WriteLine($"{dataset} missing: writing it with make_dataset.py");
    Process.Start("python3", Path.Combine(root, "molap", "benchmark", "languages", "make_dataset.py"))!.WaitForExit();
}
var tmp = Directory.CreateTempSubdirectory("molap-csharp-bench").FullName;
var results = new List<object>();
Console.WriteLine($"MOLAP {DataFrame.Version} ({DataFrame.LibraryPath}), Microsoft.Data.Analysis {Version(typeof(MDA.DataFrame))}, {RuntimeInformation.FrameworkDescription}");

// ---- Read CSV ---------------------------------------------------------------------------------------------------------

// Microsoft.Data.Analysis guesses the types from the first rows and takes float (32 bits) for decimals: the types are
// given, double for value, as MOLAP infers them
var types = new[] { typeof(int), typeof(string), typeof(double), typeof(int) };
Compare("Read CSV", () => DataFrame.ReadCsv(dataset), () => MDA.DataFrame.LoadCsv(dataset, dataTypes: types));
using var m = DataFrame.ReadCsv(dataset);
var d = MDA.DataFrame.LoadCsv(dataset, dataTypes: types);
var rows = m.Height;
Check("Read CSV: rows", rows, d.Rows.Count);
Check("Read CSV: types of MOLAP", "i32,str,f64,i32", string.Join(",", m.DTypes));

using var mc = DataFrame.FromColumns(
    ("category", Enumerable.Range(0, Categories).Select(i => $"cat-{i}").ToArray()),
    ("region", Enumerable.Range(0, Categories).Select(i => $"region-{i % 10}").ToArray()),
    ("weight", Enumerable.Range(0, Categories).Select(i => i / 1000.0).ToArray()));
var dc = new MDA.DataFrame(
    new MDA.StringDataFrameColumn("category", Enumerable.Range(0, Categories).Select(i => $"cat-{i}")),
    new MDA.StringDataFrameColumn("region", Enumerable.Range(0, Categories).Select(i => $"region-{i % 10}")),
    new MDA.DoubleDataFrameColumn("weight", Enumerable.Range(0, Categories).Select(i => i / 1000.0)));

// ---- Filter -----------------------------------------------------------------------------------------------------------

Compare("Filter",
    () => { using var v = m.Filter("value > 0.5"); return v.Collect(); },
    () => d.Filter(d["value"].ElementwiseGreaterThan(0.5)));
using (var v = m.Filter("value > 0.5"))
    Check("Filter: rows", v.Height, d.Filter(d["value"].ElementwiseGreaterThan(0.5)).Rows.Count);

// ---- Computed column: a new frame, the other columns shared --------------------------------------------------------------

MDA.DataFrame DAmount()
{
    var amount = d["value"] * d["qty"];
    amount.SetName("amount");
    return new MDA.DataFrame(d.Columns.Append(amount));
}
Compare("Computed column", () => { using var v = m.WithColumn("amount", "value * qty"); return v.Collect(); }, DAmount);
using (var v = m.WithColumn("amount", "value * qty"))
    Close("Computed column: sum", v.GetDoubleArray("amount").Sum(), Doubles(DAmount()["amount"]).Sum());

// ---- Sorts ------------------------------------------------------------------------------------------------------------

Compare("Sort by value", () => { using var v = m.Sort("value"); return v.Collect(); }, () => d.OrderBy("value"));
using (var v = m.Sort("value"))
    Check("Sort by value: values", true, v.GetDoubleArray("value").SequenceEqual(Doubles(d.OrderBy("value")["value"])));

Compare("Sort by category", () => { using var v = m.Sort("category"); return v.Collect(); }, () => d.OrderBy("category"));
using (var v = m.Sort("category"))
{
    var sorted = d.OrderBy("category");
    Check("Sort by category: categories", true, v.GetStrings("category").SequenceEqual(Strings(sorted["category"])));
    // Microsoft.Data.Analysis' sort is not stable (and sorts by one column only): its ids within a category are in
    // another order than MOLAP's, which keeps that of the file; the same ids all the same
    var ids = v.GetDoubleArray("id");
    Check("Sort by category: ids", true, ids.Order().SequenceEqual(Doubles(sorted["id"]).Order()));
    Check("Sort by category: MOLAP's stable", true, v.GetStrings("category").Zip(ids).Zip(v.GetStrings("category").Zip(ids).Skip(1))
        .All(p => p.First.First != p.Second.First || p.First.Second < p.Second.Second));
}

// ---- Groups -----------------------------------------------------------------------------------------------------------

Compare("Group by, sum",
    () => { using var v = m.GroupBy("category").Agg("sum(value)"); return v.Collect(); },
    () => d.GroupBy("category").Sum("value"));
using (var v = m.GroupBy("category").Agg("sum(value)"))
    CheckGroups("Group by, sum", v, "value", d.GroupBy("category").Sum("value"), "value");

// one call per function in Microsoft.Data.Analysis, side by side (the same groups in the same order)
MDA.DataFrame DThree()
{
    var g = d.GroupBy("category");
    var sums = g.Sum("value");
    var means = g.Mean("qty");
    var counts = g.Count("qty");
    means.Columns.RenameColumn("qty", "mean");
    counts.Columns.RenameColumn("qty", "count");
    return new MDA.DataFrame(sums["category"], sums["value"], means["mean"], counts["count"]);
}
DataFrame MThree() { using var v = m.GroupBy("category").Agg("sum(value) as sum", "mean(qty) as mean", "count() as count"); return v.Collect(); }
Compare("Group by, 3 aggregates", MThree, DThree);
using (var v = MThree())
{
    var three = DThree();
    CheckGroups("Group by, 3 aggregates: sum", v, "sum", three, "value");
    CheckGroups("Group by, 3 aggregates: mean", v, "mean", three, "mean");
    CheckGroups("Group by, 3 aggregates: count", v, "count", three, "count");
}

// ---- Join -------------------------------------------------------------------------------------------------------------

Compare("Join",
    () => { using var v = m.Join(mc, "category"); return v.Collect(); },
    () => d.Merge<string>(dc, "category", "category", joinAlgorithm: MDA.JoinAlgorithm.Inner));
using (var v = m.Join(mc, "category"))
{
    var j = d.Merge<string>(dc, "category", "category", joinAlgorithm: MDA.JoinAlgorithm.Inner);
    Check("Join: rows", v.Height, j.Rows.Count);
    Close("Join: weight", v.GetDoubleArray("weight").Sum(), Doubles(j["weight"]).Sum());
}

// ---- Filter, group by ---------------------------------------------------------------------------------------------------

DataFrame MFilterGroup() { using var f = m.Filter("value > 0.5"); using var v = f.GroupBy("category").Agg("sum(qty)"); return v.Collect(); }
MDA.DataFrame DFilterGroup() => d.Filter(d["value"].ElementwiseGreaterThan(0.5)).GroupBy("category").Sum("qty");
Compare("Filter, group by", MFilterGroup, DFilterGroup);
using (var v = MFilterGroup()) CheckGroups("Filter, group by", v, "qty", DFilterGroup(), "qty");

// ---- Unique: Microsoft.Data.Analysis has none, LINQ's Distinct over the column ------------------------------------------

Compare("Unique",
    () => { using var u = m.Unique("category"); using var v = u.Select("category"); return v.Collect(); },
    () => new MDA.StringDataFrameColumn("category", ((MDA.StringDataFrameColumn)d["category"]).Distinct()));
using (var u = m.Unique("category"))
{
    var molap = u.GetStrings("category").ToHashSet();
    Check("Unique: count", Categories, molap.Count);
    Check("Unique", true, molap.SetEquals(((MDA.StringDataFrameColumn)d["category"]).Distinct()));
}

// ---- Value counts -----------------------------------------------------------------------------------------------------

Compare("Value counts", () => { using var v = m.ValueCounts("category"); return v.Collect(); }, () => d["category"].ValueCounts());
using (var v = m.ValueCounts("category"))
{
    var counts = d["category"].ValueCounts();
    var molap = v.GetStrings("category").Zip(v.GetDoubleArray("count")).ToDictionary(p => p.First!, p => p.Second);
    var other = Strings(counts.Columns[0]).Zip(Doubles(counts.Columns[1])).ToDictionary(p => p.First!, p => p.Second);
    Check("Value counts", true, molap.Count == other.Count && molap.All(p => other[p.Key] == p.Value));
}

// ---- Write CSV --------------------------------------------------------------------------------------------------------

var mf = Path.Combine(tmp, "molap.csv");
var df = Path.Combine(tmp, "mda.csv");
Compare("Write CSV", () => { m.WriteCsv(mf); return null; }, () => { MDA.DataFrame.SaveCsv(d, df); return null; });
Check("Write CSV: lines of MOLAP", rows + 1, File.ReadLines(mf).LongCount());
Check("Write CSV: lines of Microsoft.Data.Analysis", rows + 1, File.ReadLines(df).LongCount());
Directory.Delete(tmp, recursive: true);

// ---- the results ------------------------------------------------------------------------------------------------------

var cores = Environment.ProcessorCount;
var target = Environment.GetEnvironmentVariable("MOLAP_BENCHMARK_TARGET") ?? "macosArm64";
var machine = Environment.GetEnvironmentVariable("MOLAP_BENCHMARK_MACHINE") ?? $"{Command("sysctl", "-n machdep.cpu.brand_string")}, {cores} cores, macOS {Command("sw_vers", "-productVersion")}";
var notes = $"{RuntimeInformation.FrameworkDescription} (Release, tiered compilation and PGO, workstation GC); MOLAP {DataFrame.Version} " +
            $"through its C library (libmolap, Kotlin/Native, {target}) and the C# binding (bindings/csharp, LibraryImport); " +
            $"Microsoft.Data.Analysis {Version(typeof(MDA.DataFrame))} on its defaults. Median of {Runs} runs after {Warmup} warm-ups, wall clock " +
            "measured in C#, the cost of crossing into the C library included. Every result materialised (MOLAP's views with Collect) and " +
            "checked against MOLAP's: sizes, sums, the sorted values, the categories and ids of the rows sorted by category, the aggregates of every group, the distinct values and their counts, the lines written. " +
            "molap_cpu_ms is the CPU time of the process during MOLAP's run: above its wall-clock time where MOLAP works on several threads: reading and writing CSV, the group-bys, the join, the distinct values and the value counts (from 131,072 rows), and the copying of its views into columns. Read CSV: Microsoft.Data.Analysis is given the types of the " +
            "columns (it guesses float, 32 bits, for decimals), MOLAP infers them. Computed column: Microsoft.Data.Analysis' product of " +
            "the columns in a new frame sharing the others. Group by, 3 aggregates: three calls on one GroupBy (Sum, Mean, Count) side by " +
            "side. Sort by category: Microsoft.Data.Analysis' sort is not stable and takes one column (no tie-break by id possible), so its " +
            "rows within a category are in another order than MOLAP's stable sort (checked: the same categories in order, the same ids). Unique: Microsoft.Data.Analysis has no unique, LINQ's Distinct over the column into a new column; MOLAP's distinct rows " +
            "of category, then the column. Value counts: Microsoft.Data.Analysis' ValueCounts of the column.";
var json = JsonSerializer.Serialize(new
{
    language = "C#",
    library = "Microsoft.Data.Analysis",
    machine,
    date = DateTime.Now.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture),
    rows,
    title = "C#: MOLAP vs Microsoft.Data.Analysis",
    source = "benchmark/languages/csharp (dotnet run -c Release)",
    notes,
    operations = results,
}, new JsonSerializerOptions { WriteIndented = true, Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping });
var output = Path.Combine(root, "molap", "benchmark", "results", "languages", "csharp-microsoft-data-analysis.json");
File.WriteAllText(output, json + "\n");
Console.WriteLine($"wrote {output}");
return;

// ---- helpers ----------------------------------------------------------------------------------------------------------

void Compare(string name, Func<object?> molap, Func<object?> other)
{
    var (mMs, mCpu) = Median(molap);
    var (oMs, _) = Median(other);
    results.Add(new { name, molap_ms = Round(mMs), other_ms = Round(oMs), molap_cpu_ms = Round(mCpu) });
    Console.WriteLine(string.Format(CultureInfo.InvariantCulture, "{0,-24} MOLAP {1,9:F2} ms   Microsoft.Data.Analysis {2,9:F2} ms   {3,7:F2}x", name, mMs, oMs, oMs / mMs));
}

(double, double) Median(Func<object?> run)
{
    GC.Collect();
    GC.WaitForPendingFinalizers();
    for (var i = 0; i < Warmup; i++) (run() as IDisposable)?.Dispose();
    var times = new double[Runs];
    var cpu = new double[Runs];
    var process = Process.GetCurrentProcess();
    for (var i = 0; i < Runs; i++)
    {
        process.Refresh();
        var c0 = process.TotalProcessorTime;
        var start = Stopwatch.GetTimestamp();
        var result = run();
        times[i] = Stopwatch.GetElapsedTime(start).TotalMilliseconds;
        process.Refresh();
        cpu[i] = (process.TotalProcessorTime - c0).TotalMilliseconds;
        (result as IDisposable)?.Dispose();
    }
    Array.Sort(times);
    Array.Sort(cpu);
    return (times[Runs / 2], cpu[Runs / 2]);
}

static double Round(double ms) => Math.Round(ms, ms >= 100 ? 1 : ms >= 1 ? 2 : 3);

static IEnumerable<double> Doubles(MDA.DataFrameColumn column)
{
    for (long i = 0; i < column.Length; i++) yield return Convert.ToDouble(column[i] ?? double.NaN, CultureInfo.InvariantCulture);
}

static IEnumerable<string?> Strings(MDA.DataFrameColumn column)
{
    for (long i = 0; i < column.Length; i++) yield return column[i]?.ToString();
}

static void Check<T>(string what, T expected, T actual)
{
    if (!EqualityComparer<T>.Default.Equals(expected, actual)) throw new Exception($"{what}: {expected} != {actual}");
}

static void Close(string what, double expected, double actual)
{
    if (Math.Abs(expected - actual) > 1e-6 * Math.Max(1, Math.Abs(expected))) throw new Exception($"{what}: {expected} != {actual}");
}

static void CheckGroups(string what, DataFrame molap, string molapColumn, MDA.DataFrame other, string otherColumn)
{
    var a = molap.GetStrings("category").Zip(molap.GetDoubleArray(molapColumn)).ToDictionary(p => p.First!, p => p.Second);
    var b = Strings(other["category"]).Zip(Doubles(other[otherColumn])).ToDictionary(p => p.First!, p => p.Second);
    Check($"{what}: groups", a.Count, b.Count);
    foreach (var (key, value) in a) Close($"{what}: {key}", value, b[key]);
}

static string Version(Type type) =>
    type.Assembly.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion.Split('+')[0] ?? "?";

static string Command(string file, string arguments)
{
    using var p = Process.Start(new ProcessStartInfo(file, arguments) { RedirectStandardOutput = true })!;
    var text = p.StandardOutput.ReadToEnd().Trim();
    p.WaitForExit();
    return text;
}

static string FindRoot()
{
    for (var dir = new DirectoryInfo(AppContext.BaseDirectory); dir != null; dir = dir.Parent)
        if (File.Exists(Path.Combine(dir.FullName, "settings.gradle.kts"))) return dir.FullName;
    throw new Exception("Cannot find the repository root above " + AppContext.BaseDirectory);
}
