# molap

Data frames of [MOLAP](https://www.molap.org), the data frame library of Macrofocus, in Python, through its C library
(libmolap): reading CSV, JSON and Parquet, filters and computed columns in MOLAP's expression language, sorting,
grouping, joins, reshaping, statistics and SQL, with conversion to and from pandas, Polars and NumPy.

```
pip install molap
```

```python
import molap

sales = molap.read_csv("sales.csv")
big = sales.filter("units >= 5").with_column("revenue", "units * price")
print(big.group_by("region").agg("sum(revenue)", orders="count()"))
print(sales.sql("SELECT city, SUM(units) AS units FROM self GROUP BY city ORDER BY units DESC"))
```

Python 3.11 or later, with nothing else to install; NumPy, pandas and Polars are used when they are there. The wheels hold
libmolap for macOS on Apple silicon, Linux (x86_64 and aarch64, with glibc, not Alpine) and Windows (x86_64). Elsewhere,
or from the source distribution, give its path in the environment variable `MOLAP_LIB`.

With `multiprocessing`, start the processes with the method `spawn` or `forkserver`: a process forked after the library was
used has none of its threads, and its calls are refused. A frame is sent to another process as the bytes of
`to_parquet()`.

Documentation: <https://www.molap.org/documentation/python/> · Source and issues:
<https://github.com/macrofocus/molap> · Apache License 2.0
