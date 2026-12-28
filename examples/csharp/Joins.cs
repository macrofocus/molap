// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class Joins : WithSales
{
    // tag::cantons[]
    private readonly DataFrame cantons = DataFrame.FromColumns(
        ("city", new[] { "Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Winterthur" }),
        ("canton", new[] { "ZH", "GE", "BE", "VD", "BS", "ZH" }));
    // end::cantons[]

    public override void Dispose()
    {
        cantons.Dispose();
        base.Dispose();
    }

    [Fact]
    public void InnerAndLeft()
    {
        // tag::inner-left[]
        using var inner = sales.Join(cantons, "city");                 // Lucerne is not in the cantons: its sale left out
        using var left = sales.Join(cantons, "city", how: "left");     // every sale, the canton of Lucerne null
        using var full = sales.Join(cantons, "city", how: "full");     // and Winterthur, without sales
        // end::inner-left[]
        Assert.Equal(11, inner.Height);
        Assert.Equal(12, left.Height);
        Assert.Equal(13, full.Height);
        Assert.Null(left.GetStrings("canton")[9]);
    }

    [Fact]
    public void SemiAnti()
    {
        // tag::semi-anti[]
        using var inCantons = sales.Join(cantons, "city", how: "semi");    // the sales of a city in the cantons
        using var elsewhere = sales.Join(cantons, "city", how: "anti");    // the others
        // end::semi-anti[]
        Assert.Equal(11, inCantons.Height);
        Assert.Equal(["Lucerne"], elsewhere.GetStrings("city"));
    }

    [Fact]
    public void Collisions()
    {
        // tag::collisions[]
        using var targets = DataFrame.FromColumns(("city", new[] { "Zurich", "Geneva" }), ("units", new[] { 20, 15 }));
        // a column of the right frame with the name of one of the left gets a suffix ("_right" by default)
        using var vsTarget = sales.Join(targets, "city", suffix: "_target");
        // end::collisions[]
        Assert.Equal(["date", "region", "city", "product", "units", "price", "units_target"], vsTarget.Columns);
        Assert.Equal(5, vsTarget.Height);
    }

    [Fact]
    public void DifferentNames()
    {
        // tag::join-columns[]
        using var places = cantons.Rename("city", "place");
        using var joined = sales.Join(places, leftOn: ["city"], rightOn: ["place"], how: "left");
        // end::join-columns[]
        Assert.Equal(12, joined.Height);
        Assert.Equal("ZH", joined.GetStrings("canton")[0]);
    }
}
