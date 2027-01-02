// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0
using Molap;

namespace Molap.Tests;

public class SqlAndDatesTest
{
    private const string Csv = "city,product,price,quantity\nZurich,apple,1.5,10\nZurich,pear,2.0,4\n" +
                               "Bern,apple,1.2,7\nGeneva,pear,2.5,\nBern,pear,2.1,3\n";

    [Fact]
    public void QueriesOneFrame()
    {
        using var sales = DataFrame.FromCsvText(Csv);
        using var revenue = sales.Sql("SELECT city, SUM(price * quantity) AS revenue, COUNT(*) AS n FROM self " +
                                      "GROUP BY city ORDER BY revenue DESC");
        Assert.Equal((3L, 3), revenue.Shape);
        Assert.Equal(["Zurich", "Bern", "Geneva"], revenue.GetStrings("city"));
        var r = revenue.GetDoubles("revenue");
        Assert.Equal(23.0, r[0]);
        Assert.Equal(14.7, r[1]!.Value, 9);
        Assert.Null(r[2]);
        var e = Assert.Throws<MolapException>(() => sales.Sql("SELECT city, ROW_NUMBER() OVER () FROM self"));
        Assert.False(string.IsNullOrEmpty(e.Message));
    }

    [Fact]
    public void QueriesAContext()
    {
        using var sales = DataFrame.FromCsvText(Csv);
        var cities = DataFrame.FromCsvText("name,country\nZurich,CH\nBern,CH\nParis,FR\n");
        using var sql = new SqlContext().Register("sales", sales).Register("cities", cities);
        cities.Dispose(); // the context keeps it
        Assert.Equal(["sales", "cities"], sql.Tables);
        using var joined = sql.Execute("SELECT c.country, SUM(s.quantity) AS units FROM sales s " +
                                       "LEFT JOIN cities c ON s.city = c.name GROUP BY c.country ORDER BY 1");
        Assert.Equal(["CH", null], joined.GetStrings("country"));
        Assert.Equal(24L, joined.GetLongs("units")[0]);

        var e = Assert.Throws<MolapException>(() => sql.Execute("SELECT nope FROM sales"));
        Assert.Contains("Unknown column 'nope'", e.Message);

        Assert.True(sql.Unregister("cities"));
        Assert.False(sql.Unregister("cities"));
        Assert.Equal(["sales"], sql.Tables);
        Assert.Throws<MolapException>(() => sql.Execute("SELECT * FROM cities"));
    }

    [Fact]
    public void DisposedContextsAreRefused()
    {
        var sql = new SqlContext();
        Assert.Empty(sql.Tables);
        sql.Dispose();
        Assert.Throws<ObjectDisposedException>(() => sql.Tables);
    }

    [Fact]
    public void ManyContextsAreReleased()
    {
        using var sales = DataFrame.FromCsvText(Csv);
        for (var i = 0; i < 2_000; i++)
        {
            var sql = new SqlContext().Register("sales", sales); // left to the finalizer
            if (i % 500 == 0) sql.Execute("SELECT COUNT(*) AS n FROM sales").Dispose();
        }
        GC.Collect();
        GC.WaitForPendingFinalizers();
        Assert.Equal(5, sales.Height);
    }

    [Fact]
    public void DatesInAndOut()
    {
        DateOnly?[] days = [new DateOnly(2026, 3, 1), null, new DateOnly(1969, 12, 31)];
        DateTime?[] times = [new DateTime(2026, 3, 1, 8, 30, 0), new DateTime(1969, 12, 31, 23, 59, 59, 999).AddTicks(9990), null];
        using var df = new DataFrameBuilder()
            .Add("day", days)
            .Add("at", times)
            .Add("plain", new[] { new DateOnly(2000, 1, 1), new DateOnly(2000, 2, 29), new DateOnly(2100, 12, 31) })
            .Build();
        Assert.Equal(["date", "datetime", "date"], df.DTypes);
        Assert.Equal(days, df.GetDates("day"));
        Assert.Equal(times, df.GetDateTimes("at"));
        Assert.Equal(DateTimeKind.Unspecified, df.GetDateTimes("at")[0]!.Value.Kind);
        Assert.Equal(new DateTime(2026, 3, 1), df.GetDateTimes("day")[0]); // a date at midnight
        Assert.Equal(new object?[] { new DateOnly(2026, 3, 1), null, new DateOnly(1969, 12, 31) }, df.GetColumn("day"));
        Assert.IsType<DateTime>(df.GetColumn("at")[0]);

        using var after = df.Filter("day >= TO_DATE('2000-01-01')");
        Assert.Equal(1, after.Height);
        using var year = df.WithColumn("year", "YEAR(day)");
        Assert.Equal([2026, null, 1969], year.GetInts("year"));
        Assert.Throws<MolapException>(() => df.GetDates("nothing"));
    }

    [Fact]
    public void TextBecomesDates()
    {
        using var df = DataFrame.FromCsvText("day,at\n2026-01-05,2026-01-05T10:15:00\n2026-02-09,2026-02-09T00:00:01\n");
        using var typed = df.WithColumn("day", "TO_DATE(day)").WithColumn("at", "TO_DATETIME(at)");
        Assert.Equal(["date", "datetime"], typed.DTypes);
        Assert.Equal([new DateOnly(2026, 1, 5), new DateOnly(2026, 2, 9)], typed.GetDates("day"));
        Assert.Equal([new DateTime(2026, 1, 5, 10, 15, 0), new DateTime(2026, 2, 9, 0, 0, 1)], typed.GetDateTimes("at"));
        using var span = typed.Sql("SELECT MIN(day) AS first, MAX(day) AS last FROM self");
        Assert.Equal(new DateOnly(2026, 2, 9), span.GetDates("last")[0]);
        using var back = DataFrame.FromParquet(typed.ToParquet());
        Assert.Equal(typed.GetDates("day"), back.GetDates("day"));
    }

    [Fact]
    public void FillsNullsAfterTheValuesType()
    {
        using var df = DataFrame.FromCsvText("a,b,c,d\n1,1.5,true,x\n,,,y\n");
        using var ints = df.FillNull("a", 2L);
        Assert.Equal("i32", ints.DType("a"));
        Assert.Equal([1, 2], ints.GetInts("a"));
        using var fromInt = df.FillNull("a", 7);       // an int is a long
        Assert.Equal([1, 7], fromInt.GetInts("a"));
        using var whole = df.FillNull("a", 2.0);       // converted to the column's class
        Assert.Equal([1, 2], whole.GetInts("a"));
        Assert.Throws<MolapException>(() => df.FillNull("a", 2.5));
        using var doubles = df.FillNull("b", 7L);
        Assert.Equal([1.5, 7.0], doubles.GetDoubles("b"));
        using var bools = df.FillNull("c", false);
        Assert.Equal([true, false], bools.GetBools("c"));
        using var text = df.FillNull("d", "z");
        Assert.Equal(["x", "y"], text.GetStrings("d"));
        using var large = new DataFrameBuilder().Add("l", new long?[] { null, 1 }).Build();
        using var exact = large.FillNull("l", 9007199254740993UL); // would be rounded as a double
        Assert.Equal([9007199254740993L, 1L], exact.GetLongs("l"));
        Assert.Throws<MolapException>(() => large.FillNull("l", ulong.MaxValue));
        Assert.Throws<MolapException>(() => df.FillNull("a", 4294967298L)); // 2 in its low 32 bits
    }

    [Fact]
    public void FillsNullsWithDates()
    {
        using var df = new DataFrameBuilder().Add("day", new DateOnly?[] { null }).Add("at", new DateTime?[] { null }).Build();
        using var filled = df.FillNull("day", DateOnly.MinValue).FillNull("at", new DateTime(1969, 12, 31, 23, 59, 59, DateTimeKind.Utc));
        Assert.Equal([DateOnly.MinValue], filled.GetDates("day"));
        Assert.Equal([new DateTime(1969, 12, 31, 23, 59, 59)], filled.GetDateTimes("at"));
        using var days = DataFrame.FromColumns(("day", new DateOnly?[] { DateOnly.MaxValue, null }));
        Assert.Throws<MolapException>(() => days.FillNull("day", new DateTime(2026, 1, 1)));
    }

    [Theory]
    [InlineData("+60000")] // whose ticks are those of the year 1544 in 64 bits
    [InlineData("+10000")]
    [InlineData("0000")]
    public void DatesBeyondThoseOfDotNetAreRefused(string year)
    {
        using var df = DataFrame.FromCsvText($"at\n{year}-01-01T00:00:00\n").WithColumn("at", "TO_DATETIME(at)");
        Assert.Throws<MolapException>(() => df.GetDateTimes("at"));
        Assert.Contains("-01-01T00:00", df.GetStrings("at")[0]);
    }

    [Fact]
    public void TheLimitsOfDotNetsDatesAreKept()
    {
        DateOnly[] days = [DateOnly.MinValue, DateOnly.MaxValue];
        DateTime[] times = [DateTime.MinValue, DateTime.MaxValue.AddTicks(-9)]; // to the microsecond
        using var df = new DataFrameBuilder().Add("day", days).Add("at", times).Build();
        Assert.Equal(days, df.GetDates("day").Select(d => d!.Value));
        Assert.Equal(times, df.GetDateTimes("at").Select(d => d!.Value));
    }

    [Fact]
    public void TablesAreNamedOnOneLine()
    {
        using var df = DataFrame.FromCsvText("a\n1\n");
        using var sql = new SqlContext();
        Assert.Throws<ArgumentException>(() => sql.Register("a\nb", df)); // would be two in Tables
        Assert.Throws<ArgumentNullException>(() => sql.Register(null!, df));
        Assert.Throws<ArgumentNullException>(() => sql.Register("a", null!));
    }

    [Fact]
    public void ClonesAndDescribes()
    {
        var df = DataFrame.FromCsvText(Csv);
        using var copy = df.Clone();
        df.Dispose();
        Assert.Equal(5, copy.Height);
        using var describe = copy.Describe();
        Assert.Equal(["str", "str", "f64", "i32"], describe.GetStrings("type"));
        Assert.Equal("str", describe.DType("top"));
        Assert.Equal("Zurich", describe.GetStrings("top")[0]);
    }

    [Fact]
    public void BuildsRefuseANameTwice()
    {
        // the C library would make a frame of two columns "a"
        Assert.Throws<ArgumentException>(() => new DataFrameBuilder().Add("a", new[] { 1, 2 }).Add("a", new[] { 3, 4 }));
        using var ok = new DataFrameBuilder().Add("d", new[] { new DateTime(2026, 1, 1) }).Build();
        Assert.Equal("datetime", ok.DType("d"));
    }
}
