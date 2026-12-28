// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class CreatingFrames
{
    public CreatingFrames() => Data.Init();

    [Fact]
    public void FromColumns()
    {
        // tag::from-columns[]
        using var cities = DataFrame.FromColumns(
            ("city", new[] { "Zurich", "Geneva", "Basel" }),
            ("population", new[] { 443_037, 209_061, 177_571 }),
            ("area", new[] { 87.88, 15.93, 23.91 }));
        // end::from-columns[]
        Assert.Equal(["city", "population", "area"], cities.Columns);
        Assert.Equal(["str", "i32", "f64"], cities.DTypes);
        Assert.Equal(23.91, cities.GetDoubles("area")[2]);
    }

    [Fact]
    public void FromBuilder()
    {
        // tag::builder[]
        using var cities = new DataFrameBuilder()
            .Add("city", new[] { "Zurich", "Geneva", "Basel" })
            .Add("population", new long[] { 443_037, 209_061, 177_571 })
            .Add("area", new double?[] { 87.88, 15.93, null })        // a missing value
            .Build();
        // end::builder[]
        Assert.Equal(3, cities.Height);
        Assert.Equal("i64", cities.DType("population"));
        Assert.Null(cities.GetDoubles("area")[2]);
    }

    [Fact]
    public void FromCsv()
    {
        // tag::from-csv[]
        using var sales = DataFrame.ReadCsv("sales.csv");
        Console.WriteLine(string.Join(", ", sales.Columns));    // date, region, city, product, units, price
        Console.WriteLine(sales.Height);                        // 12
        // end::from-csv[]
        Assert.Equal(12, sales.Height);
        Assert.Equal(["date", "region", "city", "product", "units", "price"], sales.Columns);
    }

    [Fact]
    public void Print()
    {
        using var sales = DataFrame.ReadCsv("sales.csv");
        // tag::print[]
        Console.WriteLine(sales.Head(3));
        // shape: (3, 6)
        // ┌────────────┬────────┬────────┬─────────┬───────┬────────┐
        // │ date       │ region │ city   │ product │ units │ price  │
        // │ str        │ str    │ str    │ str     │ i32   │ f64    │
        // ├────────────┼────────┼────────┼─────────┼───────┼────────┤
        // │ 2026-01-05 │ East   │ Zurich │ Laptop  │     3 │ 1200.0 │
        // │ 2026-01-05 │ West   │ Geneva │ Phone   │    10 │  650.0 │
        // │ 2026-01-12 │ East   │ Zurich │ Phone   │     7 │  650.0 │
        // └────────────┴────────┴────────┴─────────┴───────┴────────┘
        // end::print[]
        using var head = sales.Head(3);
        var text = head.ToString();
        Assert.StartsWith("shape: (3, 6)", text);
        Assert.Contains("│ 2026-01-12 │ East   │ Zurich │ Phone   │     7 │  650.0 │", text);
    }
}
