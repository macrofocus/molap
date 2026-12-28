# molap

Data frames of [MOLAP](https://www.molap.org), the data frame library of Macrofocus, in Python, through its C library
(libmolap): reading CSV, JSON and Parquet, filters and computed columns in MOLAP's expression language, sorting,
grouping, joins, reshaping, statistics and SQL, with conversion to and from pandas, Polars and NumPy.

```python
import molap

sales = molap.read_csv("sales.csv")
big = sales.filter("units >= 5").with_column("revenue", "units * price")
print(big.group_by("region").agg("sum(revenue)", orders="count()"))
print(sales.sql("SELECT city, SUM(units) AS units FROM self GROUP BY city ORDER BY units DESC"))
```

The wheels of macOS (arm64), Linux (x86_64 and aarch64) and Windows (x86_64) hold libmolap. Elsewhere, or from the
source distribution, give its path in `MOLAP_LIB`.

Documentation: <https://www.molap.org/documentation/>
