// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0
using System.Diagnostics;
using System.Runtime.CompilerServices;
using Molap;

namespace Molap.Tests;

public class DataFrameTest
{
    private const string Csv = "city,product,price,quantity\nZurich,apple,1.5,10\nZurich,pear,2.0,4\n" +
                               "Bern,apple,1.2,7\nGeneva,pear,2.5,\nBern,pear,2.1,3\n";

    [Fact]
    public void ReadsCsvText()
    {
        using var df = DataFrame.FromCsvText(Csv);
        Assert.Equal((5L, 4), df.Shape);
        Assert.Equal(["city", "product", "price", "quantity"], df.Columns);
        Assert.Equal(["str", "str", "f64", "i32"], df.DTypes);
        Assert.Equal([10, 4, 7, null, 3], df.GetInts("quantity"));
        Assert.Contains("Zurich", df.ToString());
        Assert.False(string.IsNullOrEmpty(DataFrame.Version));
    }

    [Fact]
    public void FiltersAndComputes()
    {
        using var df = DataFrame.FromCsvText(Csv);
        using var revenue = df.WithColumn("revenue", "price * quantity");
        using var big = revenue.Filter("revenue > 8");
        Assert.Equal(2, big.Height);
        Assert.Equal([15.0, 8.4], big.GetDoubles("revenue").Select(v => Math.Round(v!.Value, 6)));
    }

    [Fact]
    public void GroupsAndSorts()
    {
        using var df = DataFrame.FromCsvText(Csv);
        using var grouped = df.GroupBy("city").Agg("sum(quantity) as units", "mean(price)", "count()");
        using var sorted = grouped.Sort("city");
        Assert.Equal(["Bern", "Geneva", "Zurich"], sorted.GetStrings("city"));
        Assert.Equal([10.0, 0.0, 14.0], sorted.GetDoubles("units"));
        Assert.Equal([2L, 1L, 2L], sorted.GetColumn("count").Select(Convert.ToInt64));
        using var down = df.Sort("price", descending: true);
        Assert.Equal("Geneva", down.GetStrings("city")[0]);
    }

    [Fact]
    public void ErrorsAreExceptions()
    {
        using var df = DataFrame.FromCsvText(Csv);
        var e = Assert.Throws<MolapException>(() => df.Filter("cost > 3"));
        Assert.Contains("cost", e.Message);
        Assert.Throws<MolapException>(() => df.GetDoubles("nothing"));
        Assert.Throws<MolapException>(() => DataFrame.ReadCsv("/no/such/file.csv"));
    }

    [Fact]
    public void BuildsFromArrays()
    {
        using var df = new DataFrameBuilder()
            .Add("x", new double?[] { 1.5, null, 3.5 })
            .Add("n", new[] { 1, 2, 3 })
            .Add("l", new long?[] { 10, null, 30 })
            .Add("b", new bool?[] { true, false, null })
            .Add("s", new[] { "a", null, "c" })
            .Build();
        Assert.Equal(["f64", "i32", "i64", "bool", "str"], df.DTypes);
        Assert.Equal([1.5, null, 3.5], df.GetDoubles("x"));
        Assert.Equal([10L, null, 30L], df.GetLongs("l"));
        Assert.Equal([true, false, null], df.GetBools("b"));
        Assert.Equal(["a", null, "c"], df.GetStrings("s"));
        Assert.Throws<ArgumentException>(() => new DataFrameBuilder().Add("a", new[] { 1 }).Add("b", new[] { 1, 2 }));
    }

    [Fact]
    public void JoinsAndConcatenates()
    {
        using var df = DataFrame.FromCsvText(Csv);
        using var cantons = DataFrame.FromColumns(("city", new[] { "Zurich", "Bern" }), ("canton", new[] { "ZH", "BE" }));
        using var inner = df.Join(cantons, "city");
        Assert.Equal(4, inner.Height);
        using var anti = df.Join(cantons, "city", how: "anti");
        Assert.Equal(["Geneva"], anti.GetStrings("city"));
        using var both = DataFrame.Concat(df, df);
        Assert.Equal(10, both.Height);
    }

    [Fact]
    public void ReshapesAndFills()
    {
        using var df = DataFrame.FromCsvText(Csv);
        using var wide = df.Pivot("city", "product", "quantity");
        Assert.Equal(["city", "apple", "pear"], wide.Columns);
        using var lng = df.Melt(["city", "product"], ["price", "quantity"]);
        Assert.Equal(10, lng.Height);
        using var filled = df.FillNull("quantity", 0);
        Assert.Equal(0, filled.GetDoubles("quantity")[3]);
        using var dropped = df.DropNulls();
        Assert.Equal(4, dropped.Height);
    }

    [Fact]
    public void RoundTripsParquetAndJson()
    {
        using var df = DataFrame.FromCsvText(Csv);
        using var back = DataFrame.FromParquet(df.ToParquet());
        Assert.Equal(df.GetStrings("city"), back.GetStrings("city"));
        using var json = DataFrame.FromJson(df.Head(2).ToJson());
        Assert.Equal(2, json.Height);
        var path = Path.Combine(Path.GetTempPath(), $"molap-{Guid.NewGuid()}.parquet");
        try
        {
            df.WriteParquet(path);
            using var file = DataFrame.ReadParquet(path);
            Assert.Equal(5, file.Height);
        }
        finally { File.Delete(path); }
    }

    [Fact]
    public void DisposedFramesAreRefused()
    {
        var df = DataFrame.FromCsvText(Csv);
        var head = df.Head(2);
        df.Dispose();
        Assert.Equal(2, head.Height); // derived frames stay valid
        Assert.Throws<ObjectDisposedException>(() => df.Height);
        head.Dispose();
    }

    [Fact]
    public void ArraysOfOtherTypesAreRefused()
    {
        // a uint[] is an int[] to the runtime: 4000000000 became -294967296
        Assert.Throws<ArgumentException>(() => new DataFrameBuilder().Add("a", new uint[] { 4_000_000_000 }));
        Assert.Throws<ArgumentException>(() => DataFrame.FromColumns(("a", new ulong[] { ulong.MaxValue })));
        Assert.Throws<ArgumentException>(() => new DataFrameBuilder().Add("a", new float[] { 1 }));
        Assert.Throws<ArgumentNullException>(() => new DataFrameBuilder().Add("a", (int[])null!));
    }

    [Fact]
    public void ColumnsWithoutValuesKeepTheirType()
    {
        foreach (var (type, arrays) in new (string, Array[])[]
                 {
                     ("f64", [new double[0], new double?[0], new double?[] { null }]),
                     ("i32", [new int[0], new int?[0], new int?[] { null }]),
                     ("i64", [new long[0], new long?[0], new long?[] { null }]),
                     ("bool", [new bool[0], new bool?[0], new bool?[] { null }]),
                     ("str", [new string[0], new string?[] { null }]),
                     ("date", [new DateOnly[0], new DateOnly?[0], new DateOnly?[] { null }]),
                     ("datetime", [new DateTime[0], new DateTime?[0], new DateTime?[] { null }]),
                 })
            foreach (var values in arrays)
            {
                using var df = DataFrame.FromColumns(("a", values));
                Assert.Equal(type, df.DType("a"));
                Assert.Equal(new object?[values.Length], df.GetColumn("a"));
            }
        using var empty = DataFrame.FromColumns(("a", new double[0]));
        Assert.Empty(empty.GetDoubleArray("a"));
    }

    [Fact]
    public void ValuesAreNotMadeUp()
    {
        using var df = DataFrame.FromColumns(
            ("l", new[] { long.MaxValue, 1L }), ("d", new[] { 1.5, double.NaN }), ("s", new[] { "7", "x" }), ("b", new[] { true, false }));
        Assert.Equal([long.MaxValue, 1L], df.GetLongs("l"));
        Assert.Equal([1.5, double.NaN], df.GetDoubles("d")); // NaN is not a null
        Assert.Throws<MolapException>(() => df.GetInts("l"));
        Assert.Throws<MolapException>(() => df.GetInts("d"));
        Assert.Throws<MolapException>(() => df.GetDoubles("s"));
        Assert.Throws<MolapException>(() => df.GetDoubleArray("b"));
        Assert.Throws<MolapException>(() => df.GetBools("l"));
        Assert.Throws<MolapException>(() => df.GetLongs("s"));
        Assert.Throws<MolapException>(() => df.GetDates("l"));
    }

    [Fact]
    public void NumbersOfRows()
    {
        using var df = DataFrame.FromColumns(("a", new[] { 1, 2, 3 }));
        const long large = (1L << 32) + 1; // 1 in its low 32 bits
        Assert.Equal(3, df.Head(large).Height);
        Assert.Equal(3, df.Tail(long.MaxValue).Height);
        Assert.Equal([2, 3], df.Slice(1, large).GetInts("a"));
        Assert.Equal(0, df.Slice(large, 1).Height);
        Assert.Equal(0, df.Head(0).Height);
        Assert.Throws<ArgumentOutOfRangeException>(() => df.Head(-1));
        Assert.Throws<ArgumentOutOfRangeException>(() => df.Tail(-1));
        Assert.Throws<ArgumentOutOfRangeException>(() => df.Slice(-1, 2));
        Assert.Throws<ArgumentOutOfRangeException>(() => df.Slice(0, -1));
    }

    [Fact]
    public void TextTheLibraryWouldCutOrChangeIsRefused()
    {
        string[] texts = ["", "\u00e9", "\ufeffa", "\U0001F600", "a\nb"];
        using var df = DataFrame.FromColumns(("s", texts));
        Assert.Equal(texts, df.GetStrings("s"));
        Assert.Throws<ArgumentException>(() => DataFrame.FromColumns(("s", new[] { "a", "b\0c" })));
        Assert.ThrowsAny<ArgumentException>(() => DataFrame.FromColumns(("s", new[] { "a", "\ud800" })));
        Assert.Throws<ArgumentException>(() => df.Filter("s = 'a'\0 AND s = 'b'"));
        Assert.Throws<ArgumentException>(() => DataFrame.FromCsvText("a\n1\0\n2\n"));
        // one that is read is kept
        using var json = DataFrame.FromJson("[{\"a\":\"x\\u0000y\"}]");
        Assert.Equal(["x\0y"], json.GetStrings("a"));
        Assert.Throws<MolapException>(() => json.ToCsv());
    }

    [Fact]
    public void DelimitersAreAscii()
    {
        using var df = DataFrame.FromCsvText("a;b\n1;2\n", ';');
        Assert.Equal(["a", "b"], df.Columns);
        Assert.Throws<ArgumentException>(() => DataFrame.FromCsvText("a\u00a7b\n1\u00a72\n", '\u00a7'));
    }

    [Fact]
    public void TwoColumnsOfOneNameAreRefused()
    {
        using var df = DataFrame.FromColumns(("a", new[] { 1 }), ("b", new[] { 2 }));
        Assert.Throws<MolapException>(() => df.Rename("a", "b"));
        Assert.Throws<MolapException>(() => df.Join(df, "a", suffix: ""));
        Assert.Throws<MolapException>(() => df.Melt(["a"], ["b"], "a", "v"));
    }

    [Fact]
    public void SumsTheColumnNamed()
    {
        using var df = DataFrame.FromColumns(("k", new[] { 1, 1 }), ("[x]", new[] { 1, 2 }), ("x", new[] { 5, 6 }), ("a]b, c)", new[] { 7, 8 }));
        using var sums = df.GroupBy("k").Sum("x", "[x]", "a]b, c)");
        Assert.Equal([11L], sums.GetLongs("x"));
        Assert.Equal([3L], sums.GetLongs("[x]"));
        Assert.Equal([15L], sums.GetLongs("a]b, c)"));
    }

    [Fact]
    public void SumsManyColumns()
    {
        // the names read again for each column: 40 times as long as the aggregations written
        var names = Enumerable.Range(0, 1_000).Select(i => $"c{i}").ToArray();
        using var df = DataFrame.FromColumns([("k", new[] { 1, 1 }), .. names.Select(c => (c, (Array)new[] { 1, 2 }))]);
        var written = Stopwatch.StartNew();
        using (var sums = df.GroupBy("k").Agg(names.Select(c => $"sum([{c}])").ToArray())) Assert.Equal(1_001, sums.Width);
        written.Stop();
        var named = Stopwatch.StartNew();
        using (var sums = df.GroupBy("k").Sum(names)) Assert.Equal([3L], sums.GetLongs("c999"));
        Assert.InRange(named.Elapsed, TimeSpan.Zero, written.Elapsed * 10);
    }

    [Fact]
    public void ResultsNobodyDisposesAreCollected()
    {
        // 4 MB each, of which the garbage collector sees a few dozen bytes
        using var df = DataFrame.FromColumns(("k", Enumerable.Range(0, 250_000).ToArray()), ("x", new double[250_000]));
        using var sql = new SqlContext().Register("t", df);
        Func<DataFrame>[] results =
        [
            () => df.GroupBy("k").Agg("sum(x)"),
            () => df.Sql("SELECT k, SUM(x) AS x FROM self GROUP BY k"),
            () => sql.Execute("SELECT k, SUM(x) AS x FROM t GROUP BY k"),
            () => df.Pivot("k", "x", "x"),
            () => df.Melt(["k"]),
            () => df.ValueCounts("k"),
        ];

        // in a method of its own, whose frame on the stack does not keep the result
        [MethodImpl(MethodImplOptions.NoInlining)]
        static WeakReference Undisposed(Func<DataFrame> result) => new(result());

        foreach (var result in results)
        {
            var first = Undisposed(result);
            for (var i = 0; i < 200 && first.IsAlive; i++) Undisposed(result);
            Assert.False(first.IsAlive);
        }
    }

    [Fact]
    public void FilesOfAnyName()
    {
        var dir = Path.Combine(Path.GetTempPath(), $"molap-\u00e9\u65e5\u672c-{Guid.NewGuid()}");
        Directory.CreateDirectory(dir);
        try
        {
            using var df = DataFrame.FromCsvText(Csv);
            var csv = Path.Combine(dir, "\u00fc \U0001F600.csv");
            var parquet = Path.Combine(dir, "\u00fc.parquet");
            df.WriteCsv(csv);
            df.WriteParquet(parquet);
            Assert.True(File.Exists(csv) && File.Exists(parquet));
            using var a = DataFrame.ReadCsv(csv);
            using var b = DataFrame.ReadParquet(parquet);
            Assert.Equal(df.GetInts("quantity"), a.GetInts("quantity"));
            Assert.Equal(df.GetInts("quantity"), b.GetInts("quantity"));
        }
        finally { Directory.Delete(dir, recursive: true); }
    }

    [Fact]
    public void EachThreadReadsItsOwnError()
    {
        using var df = DataFrame.FromCsvText(Csv);
        Parallel.For(0, 2_000, i =>
        {
            var e = Assert.Throws<MolapException>(() => df.GetInts($"c{i}"));
            Assert.Contains($"'c{i}'", e.Message);
        });
    }

    [Fact]
    public async Task FramesDisposedWhileRead()
    {
        for (var round = 0; round < 200; round++)
        {
            var df = DataFrame.FromCsvText(Csv);
            var reads = Enumerable.Range(0, 4).Select(_ => Task.Run(() =>
            {
                try { for (var i = 0; i < 20; i++) Assert.Equal("Zurich", df.GetStrings("city")[0]); }
                catch (ObjectDisposedException) { }
            })).ToArray();
            df.Dispose();
            await Task.WhenAll(reads);
        }
    }
}
