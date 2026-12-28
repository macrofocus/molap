# Molap

Data frames of [MOLAP](https://www.molap.org), the data frame library of Macrofocus, in Elixir: a NIF over its C
library, libmolap. Reading CSV, JSON and Parquet, filters and computed columns in MOLAP's expression language, sorting,
grouping, joins, reshaping, statistics and SQL.

```elixir
{:ok, sales} = Molap.read_csv("sales.csv")
{:ok, big} = sales |> Molap.filter("units >= 5") |> Molap.with_column("revenue", "units * price")
Molap.sql(big, "SELECT city, SUM(revenue) AS revenue FROM self GROUP BY city")
```

The NIF is compiled at installation (a C compiler is needed) and links libmolap statically, from the archive of the
platform it downloads, pinned and checked by SHA-256: macOS arm64, Linux x86_64 and aarch64. `MOLAP_LIB` gives another
libmolap instead.

Documentation: <https://www.molap.org/documentation/>
