// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class Interop
{
    private record Sale(string City, int Units, double Price);

    [Fact]
    public void Records()
    {
        // tag::records[]
        var orders = new List<Sale> { new("Zurich", 3, 1200.0), new("Geneva", 10, 650.0), new("Bern", 4, 480.0) };

        // into MOLAP: an array per column
        using var df = DataFrame.FromColumns(
            ("city", orders.Select(o => o.City).ToArray()),
            ("units", orders.Select(o => o.Units).ToArray()),
            ("price", orders.Select(o => o.Price).ToArray()));
        using var big = df.WithColumn("revenue", "units * price").Filter("revenue > 3000");

        // and out: the columns as arrays, zipped into tuples (or records)
        var rows = big.GetStrings("city").Zip(big.GetDoubleArray("revenue"), (city, revenue) => (city, revenue)).ToList();
        // [(Zurich, 3600), (Geneva, 6500)]
        // end::records[]
        Assert.Equal([("Zurich", 3600.0), ("Geneva", 6500.0)], rows);
    }

    [Fact]
    public void Nullable()
    {
        // tag::nullable[]
        using var df = DataFrame.FromCsvText("city,units\nZurich,3\nGeneva,\nBern,4");
        int?[] units = df.GetInts("units");            // [3, null, 4]: a null where the value is missing
        double[] raw = df.GetDoubleArray("units");     // [3, NaN, 4]: unboxed, NaN where missing
        object?[] boxed = df.GetColumn("units");       // after the type of the column (i32: int)
        // end::nullable[]
        Assert.Equal([3, null, 4], units);
        Assert.True(double.IsNaN(raw[1]));
        Assert.Equal(3, boxed[0]);
    }
}
