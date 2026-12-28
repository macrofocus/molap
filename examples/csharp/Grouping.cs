// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class Grouping : WithSales
{
    [Fact]
    public void Simple()
    {
        // tag::group-sum[]
        using var unitsByRegion = sales.GroupBy("region").Sum("units");
        // region  | units
        // East    | 15
        // West    | 22
        // Central | 8
        // North   | 10
        // end::group-sum[]
        Assert.Equal(["East", "West", "Central", "North"], unitsByRegion.GetStrings("region"));
        Assert.Equal([15L, 22L, 8L, 10L], unitsByRegion.GetLongs("units"));
    }

    [Fact]
    public void Aggregate()
    {
        // tag::group-aggregate[]
        using var summary = sales.GroupBy("product").Agg(
            "sum(units)",
            "mean(price) as average price",
            "count() as orders",
            "n_unique(city) as cities",
            "median(units) as median units");
        // end::group-aggregate[]
        Assert.Equal(["product", "units", "average price", "orders", "cities", "median units"], summary.Columns);
        Assert.Equal(["Laptop", "Phone", "Tablet"], summary.GetStrings("product"));
        Assert.Equal([4, 5, 3], summary.GetInts("orders"));
        Assert.Equal([2.0, 7.0, 5.0], summary.GetDoubles("median units"));
    }

    [Fact]
    public void SeveralKeys()
    {
        // tag::group-keys[]
        using var byRegionAndProduct = sales.GroupBy("region", "product").Sum("units");
        // end::group-keys[]
        Assert.Equal(["region", "product", "units"], byRegionAndProduct.Columns);
        Assert.Equal(11, byRegionAndProduct.Height);
    }
}
