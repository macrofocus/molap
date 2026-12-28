// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class Reshaping : WithSales
{
    [Fact]
    public void Pivots()
    {
        // tag::pivot[]
        // a row per region, a column per product, the units sold
        using var wide = sales.Pivot("region", "product", "units");
        // region  | Laptop | Phone | Tablet
        // East    | 3      | 7     | 5
        // West    | 2      | 14    | 6
        // Central | 1      | 3     | 4
        // North   | 2      | 8     |
        using var counts = sales.Pivot("region", "product", "units", aggregate: "count");
        // end::pivot[]
        Assert.Equal(["region", "Laptop", "Phone", "Tablet"], wide.Columns);
        Assert.Equal([7.0, 14.0, 3.0, 8.0], wide.GetDoubles("Phone"));
        Assert.Null(wide.GetDoubles("Tablet")[3]);
        Assert.Equal([1, 1, 1, 1], counts.GetInts("Laptop"));
    }

    [Fact]
    public void Gather()
    {
        // tag::gather[]
        using var wide = DataFrame.FromColumns(
            ("city", new[] { "Zurich", "Bern" }), ("2025", new[] { 10, 4 }), ("2026", new[] { 12, 6 }));
        using var tall = wide.Melt(["city"], variableName: "year", valueName: "units");
        // city   | year | units
        // Zurich | 2025 | 10
        // Zurich | 2026 | 12
        // Bern   | 2025 | 4
        // Bern   | 2026 | 6
        // end::gather[]
        Assert.Equal(["city", "year", "units"], tall.Columns);
        Assert.Equal([10, 12, 4, 6], tall.GetInts("units"));
        Assert.Equal(["2025", "2026", "2025", "2026"], tall.GetStrings("year"));
    }

    [Fact]
    public void Concat()
    {
        // tag::concat[]
        using var january = DataFrame.FromColumns(("city", new[] { "Zurich" }), ("units", new[] { 15 }));
        using var february = DataFrame.FromColumns(("city", new[] { "Basel" }), ("units", new[] { 10 }), ("price", new[] { 650.0 }));
        using var both = DataFrame.Concat(january, february);      // the rows of one after the other, price null in January
        // end::concat[]
        Assert.Equal(2, both.Height);
        Assert.Equal(["city", "units", "price"], both.Columns);
        Assert.Equal([null, 650.0], both.GetDoubles("price"));
    }
}
