// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class SelectingFiltering : WithSales
{
    [Fact]
    public void Columns()
    {
        // tag::select-columns[]
        using var slim = sales.Select("city", "units");
        using var noDate = sales.Drop("date");
        using var renamed = sales.Rename("units", "quantity");
        // end::select-columns[]
        Assert.Equal(["city", "units"], slim.Columns);
        Assert.Equal(5, noDate.Width);
        Assert.Equal("quantity", renamed.Columns[4]);
    }

    [Fact]
    public void Rows()
    {
        // tag::rows[]
        using var firstThree = sales.Head(3);
        using var lastTwo = sales.Tail(2);
        using var skipTen = sales.Slice(10, 5);              // from row 10, at most 5 rows
        string? city = sales.GetStrings("city")[0];
        Console.WriteLine(city);                             // Zurich
        // end::rows[]
        Assert.Equal(3, firstThree.Height);
        Assert.Equal(["Lausanne", "Basel"], lastTwo.GetStrings("city"));
        Assert.Equal(2, skipTen.Height);
        Assert.Equal("Zurich", city);
    }

    [Fact]
    public void FilterRows()
    {
        // tag::filter[]
        using var zurich = sales.Filter("city = 'Zurich'");
        using var bigOrders = sales.Filter("units >= 5 AND product != 'Laptop'");
        using var february = sales.Filter("date >= '2026-02-01'");      // ISO dates compare as text
        // end::filter[]
        Assert.Equal(3, zurich.Height);
        Assert.Equal([10, 7, 5, 6, 8], bigOrders.GetInts("units"));
        Assert.Equal(4, february.Height);
    }

    [Fact]
    public void Distinct()
    {
        // tag::unique[]
        using var products = sales.Unique("product");                    // the first row of each product
        using var places = sales.Unique("region", "city");
        // end::unique[]
        Assert.Equal(["Laptop", "Phone", "Tablet"], products.GetStrings("product"));
        Assert.Equal(6, places.Height);
    }
}
