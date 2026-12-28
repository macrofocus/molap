// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class ReadingWriting : WithSales
{
    private readonly string folder = Directory.CreateTempSubdirectory("molap-examples").FullName;

    public override void Dispose()
    {
        base.Dispose();
        Directory.Delete(folder, recursive: true);
    }

    [Fact]
    public void Csv()
    {
        var path = Path.Combine(folder, "copy.csv");
        // tag::csv[]
        using var sales = DataFrame.ReadCsv("sales.csv");
        using var semicolons = DataFrame.FromCsvText("city;units\nZurich;3\nBern;4", delimiter: ';');

        string text = sales.Select("city", "units").Head(2).ToCsv();
        // city,units
        // Zurich,3
        // Geneva,10
        sales.WriteCsv(path);
        // end::csv[]
        Assert.Equal(2, semicolons.Height);
        Assert.Equal("city,units\nZurich,3\nGeneva,10\n", text.ReplaceLineEndings("\n"));
        using var copy = DataFrame.ReadCsv(path);
        Assert.Equal(sales.GetStrings("city"), copy.GetStrings("city"));
    }

    [Fact]
    public void Json()
    {
        // tag::json[]
        string json = sales.Select("city", "units").Head(2).ToJson();
        // [{"city":"Zurich","units":3},{"city":"Geneva","units":10}]

        using var back = DataFrame.FromJson(json);
        // end::json[]
        Assert.Equal("""[{"city":"Zurich","units":3},{"city":"Geneva","units":10}]""", string.Concat(json.Where(c => !char.IsWhiteSpace(c))));
        Assert.Equal(10, back.GetInts("units")[1]);
    }

    [Fact]
    public void Parquet()
    {
        var path = Path.Combine(folder, "sales.parquet");
        // tag::parquet[]
        sales.WriteParquet(path);
        using var again = DataFrame.ReadParquet(path);

        byte[] bytes = sales.ToParquet();                 // in memory, as for a database or a web response
        using var fromBytes = DataFrame.FromParquet(bytes);
        // end::parquet[]
        Assert.Equal(12, again.Height);
        Assert.Equal(sales.Columns, again.Columns);
        Assert.Equal(1200.0, again.GetDoubles("price")[0]);
        Assert.Equal(sales.GetInts("units"), fromBytes.GetInts("units"));
    }
}
