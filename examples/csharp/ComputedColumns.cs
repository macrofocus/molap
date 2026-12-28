// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class ComputedColumns : WithSales
{
    [Fact]
    public void Computed()
    {
        // tag::add-computed[]
        // computed a whole column at a time, from the arrays of the columns
        using var df = sales.WithColumn("revenue", "units * price");
        Console.WriteLine(df.GetDoubleArray("revenue").Sum());         // 37600
        // end::add-computed[]
        Assert.Equal(37_600.0, df.GetDoubleArray("revenue").Sum());
    }

    [Fact]
    public void Several()
    {
        // tag::add-several[]
        using var df = sales
            .WithColumn("revenue", "units * price")
            .WithColumn("label", "product + ' in ' + city");
        // end::add-several[]
        Assert.Equal("Laptop in Zurich", df.GetStrings("label")[0]);
        Assert.Equal(8, df.Width);
    }

    [Fact]
    public void Replace()
    {
        // tag::insert-replace[]
        using var withVat = sales.WithColumn("price", "price * 1.081");      // replaced, in its place
        using var cents = sales.WithColumn("cents", "ROUND(price * 100)").Drop("price");
        // end::insert-replace[]
        Assert.Equal(sales.Columns, withVat.Columns);
        Assert.Equal(1297.2, withVat.GetDoubles("price")[0]!.Value, 9);
        Assert.Equal(120_000.0, cents.GetDoubles("cents")[0]);
    }
}
