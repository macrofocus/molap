// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

namespace Molap.Examples;

public class Sql : WithSales
{
    [Fact]
    public void Query()
    {
        // tag::sql-query[]
        // the frame is the table "self"
        using var byCity = sales.Sql("""
            SELECT city, SUM(units) AS units, SUM(units * price) AS revenue
            FROM self
            GROUP BY city
            ORDER BY revenue DESC
            """);
        // city     | units | revenue
        // Zurich   | 15    | 10550.0
        // Geneva   | 16    | 9380.0
        // Basel    | 10    | 7600.0
        // Lausanne | 6     | 5000.0
        // Bern     | 5     | 3120.0
        // Lucerne  | 3     | 1950.0
        // end::sql-query[]
        Assert.Equal(["city", "units", "revenue"], byCity.Columns);
        Assert.Equal(["Zurich", "Geneva", "Basel", "Lausanne", "Bern", "Lucerne"], byCity.GetStrings("city"));
        Assert.Equal([15L, 16L, 10L, 6L, 5L, 3L], byCity.GetLongs("units"));
        Assert.Equal([10550.0, 9380.0, 7600.0, 5000.0, 3120.0, 1950.0], byCity.GetDoubles("revenue"));
    }

    [Fact]
    public void Context()
    {
        // tag::sql-context[]
        using var cantons = DataFrame.FromColumns(
            ("city", new[] { "Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Lucerne" }),
            ("canton", new[] { "ZH", "GE", "BE", "VD", "BS", "LU" }),
            ("population", new[] { 1_620_000, 520_000, 1_060_000, 840_000, 200_000, 420_000 }));
        // the context keeps the frames registered under their names; disposing it releases them
        using var sql = new SqlContext()
            .Register("sales", sales)
            .Register("cantons", cantons);
        Console.WriteLine(string.Join(", ", sql.Tables));   // sales, cantons
        using var orders = sql.Execute("SELECT region, COUNT(*) AS orders FROM sales GROUP BY region ORDER BY region");
        // region  | orders
        // Central | 3
        // East    | 3
        // North   | 2
        // West    | 4
        // end::sql-context[]

        // tag::sql-join[]
        using var revenue = sql.Execute("""
            SELECT c.canton, SUM(s.units * s.price) AS revenue
            FROM sales s JOIN cantons c ON s.city = c.city
            GROUP BY c.canton
            ORDER BY revenue DESC
            LIMIT 3
            """);
        // canton | revenue
        // ZH     | 10550.0
        // GE     | 9380.0
        // BS     | 7600.0
        // end::sql-join[]
        Assert.Equal(["sales", "cantons"], sql.Tables);
        Assert.Equal(["Central", "East", "North", "West"], orders.GetStrings("region"));
        Assert.Equal([3L, 3L, 2L, 4L], orders.GetLongs("orders"));
        Assert.Equal(["ZH", "GE", "BS"], revenue.GetStrings("canton"));
        Assert.Equal([10550.0, 9380.0, 7600.0], revenue.GetDoubles("revenue"));
    }
}
