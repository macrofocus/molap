// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class Statistics : WithSales
{
    [Fact]
    public void Columns()
    {
        // tag::column-statistics[]
        // a group by without keys: one row, the statistics of the whole frame
        using var stats = sales.GroupBy().Agg(
            "sum(units) as total",              // 55
            "mean(units) as mean",              // 4.583…
            "median(units) as median",          // 4.0
            "min(price) as cheapest",           // 480.0
            "max(price) as dearest",            // 1200.0
            "std(units) as std");               // the sample standard deviation
        // end::column-statistics[]
        Assert.Equal([55L], stats.GetLongs("total"));
        Assert.Equal([4.0], stats.GetDoubles("median"));
        Assert.Equal([480.0], stats.GetDoubles("cheapest"));
        Assert.Equal(2.7122058561364044, stats.GetDoubles("std")[0]!.Value, 12);
    }

    [Fact]
    public void DescribeAll()
    {
        // tag::describe[]
        using var summary = sales.Describe();
        // a row per column: name, type, count, unique, nulls, top, freq, mean, std, min, p25, median, p75, max
        // end::describe[]
        Assert.Equal(["name", "type", "count", "unique", "nulls", "top", "freq", "mean", "std", "min", "p25", "median", "p75", "max"], summary.Columns);
        Assert.Equal(6, summary.Height);
        Assert.Equal(4.583333333333333, summary.GetDoubles("mean")[4]!.Value, 12);
    }

    [Fact]
    public void Counts()
    {
        // tag::value-counts[]
        using var products = sales.ValueCounts("product");
        // product | count
        // Phone   | 5
        // Laptop  | 4
        // Tablet  | 3
        // end::value-counts[]
        Assert.Equal(["product", "count"], products.Columns);
        Assert.Equal([5, 4, 3], products.GetInts("count"));
    }
}
