// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class Dates : WithSales
{
    [Fact]
    public void InAndOut()
    {
        // tag::dates[]
        // the CSV reader keeps ISO dates as text: TO_DATE makes them dates
        using var dated = sales.WithColumn("date", "TO_DATE(date)");
        Console.WriteLine(dated.DType("date"));                 // date
        DateOnly?[] days = dated.GetDates("date");              // 2026-01-05, 2026-01-05, 2026-01-12…
        using var february = dated.Filter("date >= TO_DATE('2026-02-01')");   // 4 rows

        // DateOnly makes a column of dates, DateTime one of date-times (of no time zone)
        using var visits = DataFrame.FromColumns(
            ("day", new[] { new DateOnly(2026, 3, 1), new DateOnly(2026, 3, 2), new DateOnly(2026, 3, 3) }),
            ("opened", new[] { new DateTime(2026, 3, 1, 8, 30, 0), new DateTime(2026, 3, 2, 12, 0, 0), new DateTime(2026, 3, 3, 17, 45, 0) }));
        Console.WriteLine(string.Join(", ", visits.DTypes));    // date, datetime
        DateTime?[] opened = visits.GetDateTimes("opened");     // 2026-03-01 08:30, …
        // end::dates[]
        Assert.Equal("date", dated.DType("date"));
        Assert.Equal(new DateOnly(2026, 1, 5), days[0]);
        Assert.Equal(4, february.Height);
        Assert.Equal(["date", "datetime"], visits.DTypes);
        Assert.Equal([new DateOnly(2026, 3, 1), new DateOnly(2026, 3, 2), new DateOnly(2026, 3, 3)], visits.GetDates("day"));
        Assert.Equal([new DateTime(2026, 3, 1, 8, 30, 0), new DateTime(2026, 3, 2, 12, 0, 0), new DateTime(2026, 3, 3, 17, 45, 0)], opened);
    }
}
