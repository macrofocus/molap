// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0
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
}
