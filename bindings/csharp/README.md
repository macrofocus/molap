# Molap

Data frames of [MOLAP](https://www.molap.org), the data frame library of Macrofocus, in .NET: a binding over its C
library, libmolap. Reading CSV, JSON and Parquet, filters and computed columns in MOLAP's expression language,
sorting, grouping, joins, reshaping, statistics and SQL.

```csharp
using Molap;

var sales = DataFrame.ReadCsv("sales.csv");
var big = sales.Filter("units >= 5").WithColumn("revenue", "units * price");
Console.WriteLine(big.Sql("SELECT city, SUM(revenue) AS revenue FROM self GROUP BY city"));
```

The package holds libmolap for macOS arm64, Linux x64 and arm64, and Windows x64 (`runtimes/<rid>/native`).
`MOLAP_LIB` gives another libmolap instead.

Documentation: <https://www.molap.org/documentation/>
