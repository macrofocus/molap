// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class Sorting : WithSales
{
    [Fact]
    public void ByColumns()
    {
        // tag::sort-by[]
        using var byCity = sales.Sort("city");
        using var byCityThenUnits = sales.Sort("city", "units");
        using var topSellers = sales.SortDescending("units").Head(3);
        // end::sort-by[]
        Assert.Equal("Basel", byCity.GetStrings("city")[0]);
        Assert.Equal([10, 8, 7], topSellers.GetInts("units"));
        Assert.Equal([2, 8], byCityThenUnits.GetInts("units").Take(2));
    }

    [Fact]
    public void Directions()
    {
        // tag::sort-dsl[]
        using var sorted = sales.Sort(["region", "units"], descending: [false, true]);
        // end::sort-dsl[]
        Assert.Equal(["Central", "Central", "Central", "East"], sorted.GetStrings("region").Take(4));
        Assert.Equal([4, 3, 1, 7], sorted.GetInts("units").Take(4));
    }
}
