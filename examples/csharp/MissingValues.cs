// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class MissingValues : IDisposable
{
    // tag::data[]
    private readonly DataFrame readings = DataFrame.FromColumns(
        ("station", new[] { "Zurich", "Bern", "Basel", "Geneva" }),
        ("temperature", new double?[] { 3.5, null, double.NaN, 6.0 }),
        ("rain", new double?[] { 1.2, 0.0, null, 2.4 }));
    // end::data[]

    public void Dispose() => readings.Dispose();

    [Fact]
    public void Drop()
    {
        // tag::drop[]
        using var withTemperature = readings.DropNulls("temperature");     // Basel's NaN kept: it is a number
        using var complete = readings.DropNulls();                          // a null in any column: dropped
        // end::drop[]
        Assert.Equal(3, withTemperature.Height);
        Assert.Equal(["Zurich", "Geneva"], complete.GetStrings("station"));
    }

    [Fact]
    public void Fill()
    {
        // tag::fill[]
        using var zeros = readings.FillNull("rain", 0.0);
        double average = readings.GetDoubles("temperature")
            .Where(t => t is { } v && !double.IsNaN(v)).Average(t => t!.Value);   // 4.75
        using var filled = readings.FillNull("temperature", average);           // the NaN stays
        // end::fill[]
        Assert.Equal(0.0, zeros.GetDoubles("rain")[2]);
        Assert.Equal(4.75, average);
        Assert.Equal([3.5, 4.75, double.NaN, 6.0], filled.GetDoubles("temperature"));
    }

    [Fact]
    public void Statistics()
    {
        // tag::statistics-skip[]
        // statistics leave the nulls out; NaN is a number, which makes them NaN
        using var stats = readings.GroupBy().Agg("sum(rain) as rain", "mean(temperature) as temperature");
        Console.WriteLine(stats.GetDoubles("rain")[0]);           // 3.6
        Console.WriteLine(stats.GetDoubles("temperature")[0]);    // NaN
        // end::statistics-skip[]
        Assert.Equal(3.6, stats.GetDoubles("rain")[0]!.Value, 9);
        Assert.True(double.IsNaN(stats.GetDoubles("temperature")[0]!.Value));
    }
}
