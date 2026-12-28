// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class Expressions : WithSales
{
    [Fact]
    public void CalculatedColumns()
    {
        // tag::expression-columns[]
        using var df = sales
            .WithColumn("revenue", "units * price")
            .WithColumn("size", "IF units >= 5 THEN 'large' ELSE 'small'")
            .WithColumn("label", "UPPER(LEFT(city, 3)) + '-' + product");
        Console.WriteLine(df.GetDoubles("revenue")[0]);     // 3600
        Console.WriteLine(df.GetStrings("size")[1]);        // large
        Console.WriteLine(df.GetStrings("label")[0]);       // ZUR-Laptop
        // end::expression-columns[]
        Assert.Equal(3600.0, df.GetDoubles("revenue")[0]);
        Assert.Equal("large", df.GetStrings("size")[1]);
        Assert.Equal("ZUR-Laptop", df.GetStrings("label")[0]);
        Assert.Equal("f64", df.DType("revenue"));
        Assert.Equal("str", df.DType("size"));
    }

    [Fact]
    public void Operators()
    {
        // tag::operators[]
        using var df = sales
            .WithColumn("discounted", "ROUND(price * 0.9)")
            .WithColumn("eastern big", "region = 'East' AND units > 4")
            .WithColumn("power", "2 ^ 10 + (7 % 4)")
            .WithColumn("row", "ROW() + 1");                // the position of the row, from 0
        // end::operators[]
        Assert.Equal(1080.0, df.GetDoubles("discounted")[0]);
        Assert.Equal([false, false, true, false, false, true], df.GetBools("eastern big").Take(6));
        Assert.Equal(1027, df.GetInts("power")[0]);
        Assert.Equal(12, df.GetInts("row")[11]);
    }

    [Fact]
    public void FieldNames()
    {
        // tag::field-names[]
        using var df = sales.Rename("price", "unit price")
            .WithColumn("revenue", "units * [unit price]")  // a name with spaces, or a keyword, in brackets
            .WithColumn("big", "revenue > 5000");           // a computed column can use another
        using var big = df.Filter("big");
        // end::field-names[]
        Assert.Equal(["Geneva", "Basel"], big.GetStrings("city"));
    }

    [Fact]
    public void Errors()
    {
        // tag::parse-errors[]
        try
        {
            sales.Filter("units * * price");
        }
        catch (MolapException e)
        {
            Console.WriteLine(e.Message);       // Unexpected '*' (at position 8 in "units * * price")
        }
        // an unknown column is an error too
        var error = Assert.Throws<MolapException>(() => sales.WithColumn("cost", "units * cost"));
        // end::parse-errors[]
        var parse = Assert.Throws<MolapException>(() => sales.Filter("units * * price"));
        Assert.Contains("position 8", parse.Message);
        Assert.Contains("cost", error.Message);
    }
}
