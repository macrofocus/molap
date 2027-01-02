# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""Tests of the Python binding of MOLAP: every function of the C library through the DataFrame API."""
from __future__ import annotations

import gc
import math
from pathlib import Path

import pytest

import molap

CSV = """city,product,price,quantity
Zurich,apple,1.5,10
Zurich,pear,2.0,4
Bern,apple,1.2,7
Geneva,pear,2.5,
Bern,pear,2.1,3
"""


@pytest.fixture
def sales() -> molap.DataFrame:
    return molap.read_csv(CSV)


def test_version() -> None:
    assert molap.version().startswith("20")


def test_read_csv_text_and_file(sales: molap.DataFrame, tmp_path: Path) -> None:
    assert sales.shape == (5, 4)
    assert sales.columns == ["city", "product", "price", "quantity"]
    assert sales.dtypes == ["str", "str", "f64", "i32"]
    assert sales.schema["quantity"] == "i32"
    assert len(sales) == 5
    assert "price" in sales and "cost" not in sales
    file = tmp_path / "sales.csv"
    file.write_text(CSV)
    assert molap.read_csv(file) == sales
    assert molap.read_csv(str(file)) == sales
    assert molap.read_csv(CSV.encode()) == sales
    semi = molap.read_csv("a;b\n1;x\n", separator=";")
    assert semi.to_dicts() == [{"a": 1, "b": "x"}]


def test_values(sales: molap.DataFrame) -> None:
    assert sales["city"] == ["Zurich", "Zurich", "Bern", "Geneva", "Bern"]
    assert sales["price"] == [1.5, 2.0, 1.2, 2.5, 2.1]
    assert sales["quantity"] == [10, 4, 7, None, 3]
    assert sales.to_dicts()[3] == {"city": "Geneva", "product": "pear", "price": 2.5, "quantity": None}
    assert sales.rows()[0] == ("Zurich", "apple", 1.5, 10)
    assert sales[["city", "price"]].columns == ["city", "price"]


def test_numpy(sales: molap.DataFrame) -> None:
    np = pytest.importorskip("numpy")
    price = sales.to_numpy("price")
    assert price.dtype == np.float64 and price.tolist() == [1.5, 2.0, 1.2, 2.5, 2.1]
    quantity = sales.to_numpy("quantity")  # a null: floats with NaN
    assert quantity.dtype == np.float64 and math.isnan(quantity[3])
    assert sales.drop_nulls().to_numpy("quantity").dtype == np.int32
    assert sales.to_numpy("city").tolist() == sales["city"]
    built = molap.from_dict({"x": np.arange(4, dtype=np.int64), "y": np.linspace(0, 1, 4), "b": np.array([True, False, True, True])})
    assert built.dtypes == ["i64", "f64", "bool"]
    assert built["x"] == [0, 1, 2, 3]
    assert built["b"] == [True, False, True, True]
    assert molap.from_dict({"i": np.array([1, 2], dtype=np.int32)}).dtypes == ["i32"]


def test_from_dict_types() -> None:
    df = molap.DataFrame({"i": [1, None, 3], "big": [1, 2**40, 3], "f": [1, 2.5, None], "s": ["a", None, "c"], "b": [True, None, False]})
    assert df.dtypes == ["i32", "i64", "f64", "str", "bool"]
    assert df["i"] == [1, None, 3]
    assert df["big"] == [1, 2**40, 3]
    assert df["f"] == [1.0, 2.5, None]
    assert df["s"] == ["a", None, "c"]
    assert df["b"] == [True, None, False]
    assert molap.DataFrame().shape == (0, 0)
    records = molap.from_records([{"a": 1, "b": "x"}, {"a": 2, "c": 0.5}])
    assert records.columns == ["a", "b", "c"]
    assert records["c"] == [None, 0.5]
    with pytest.raises(molap.MolapError):
        molap.from_dict({"a": [1, 2], "b": [1]})


def test_unicode() -> None:
    df = molap.from_dict({"city": ["Zürich", "Genève", None, "Biel/Bienne"]})
    assert df["city"] == ["Zürich", "Genève", None, "Biel/Bienne"]
    assert molap.read_csv("city,n\nZürich,1\nGenève,2\n")["city"] == ["Zürich", "Genève"]


def test_rows(sales: molap.DataFrame) -> None:
    assert sales.head(2)["city"] == ["Zurich", "Zurich"]
    assert sales.tail(2)["city"] == ["Geneva", "Bern"]
    assert sales.slice(1, 2)["product"] == ["pear", "apple"]
    assert sales.slice(3)["city"] == ["Geneva", "Bern"]
    assert sales.filter("price > 2 AND product = 'pear'")["city"] == ["Geneva", "Bern"]
    assert sales.sort("price")["price"] == [1.2, 1.5, 2.0, 2.1, 2.5]
    assert sales.sort("city", "price", descending=[False, True])["price"] == [2.1, 1.2, 2.5, 2.0, 1.5]
    assert sales.sort(["price"], descending=True)["price"][0] == 2.5
    assert sales.unique("city")["city"] == ["Zurich", "Bern", "Geneva"]
    assert sales.unique().height == 5
    assert sales.drop_nulls().height == 4
    assert sales.drop_nulls("price").height == 5


def test_fill_null() -> None:
    df = molap.read_csv("a,b,s\n1,,x\n,2.5,\n")
    assert df.fill_null(0)["a"] == [1, 0]
    assert df.fill_null(0)["b"] == [0.0, 2.5]
    assert df.fill_null("?")["s"] == ["x", "?"]
    assert df.fill_null({"b": -1.0, "s": "none"}).to_dicts()[1] == {"a": None, "b": 2.5, "s": "none"}
    assert df.fill_null(9, subset="b")["a"] == [1, None]


def test_columns(sales: molap.DataFrame) -> None:
    assert sales.select("city", "price").columns == ["city", "price"]
    assert sales.select(["price"]).width == 1
    assert sales.drop("product").columns == ["city", "price", "quantity"]
    assert sales.rename({"quantity": "units", "price": "unit price"}).columns == ["city", "product", "unit price", "units"]
    revenue = sales.with_column("revenue", "price * quantity")
    assert revenue["revenue"][:3] == [15.0, 8.0, pytest.approx(8.4)]
    doubled = sales.with_column("price", "price * 2")
    assert doubled.columns == sales.columns and doubled["price"][0] == 3.0
    several = sales.with_columns(revenue="price * quantity", big="revenue > 8")
    assert several["big"] == [True, False, True, None, False]


def test_group_by(sales: molap.DataFrame) -> None:
    grouped = sales.group_by("city").agg("sum(quantity) as units", "mean(price)", "count()").sort("city")
    assert grouped.columns == ["city", "units", "price", "count"]
    assert grouped["units"] == [10, 0, 14]
    assert grouped["count"] == [2, 1, 2]
    named = sales.group_by("city").agg(top="max(price)", n="n_unique(product)")
    assert named.columns == ["city", "top", "n"]
    assert sales.group_by("city").count()["count"] == [2, 2, 1]
    assert sales.group_by("city", "product").sum("quantity").height == 5
    with pytest.raises(molap.MolapError, match="aggregation"):
        sales.group_by("city").agg("total(price)")


def test_join(sales: molap.DataFrame) -> None:
    cantons = molap.from_dict({"city": ["Zurich", "Bern"], "canton": ["ZH", "BE"]})
    assert sales.join(cantons, on="city").height == 4
    left = sales.join(cantons, on="city", how="left")
    assert left.height == 5 and left["canton"][3] is None
    assert sales.join(cantons, on="city", how="anti")["city"] == ["Geneva"]
    assert sales.join(cantons, on="city", how="semi").height == 4
    renamed = cantons.rename({"city": "town"})
    assert sales.join(renamed, left_on="city", right_on="town").height == 4
    prices = molap.from_dict({"city": ["Zurich"], "price": [9.9]})
    assert sales.join(prices, on="city", suffix="_list").columns[-1] == "price_list"
    with pytest.raises(molap.MolapError):
        sales.join(cantons)


def test_concat_pivot_melt(sales: molap.DataFrame) -> None:
    both = molap.concat([sales.head(2), sales.tail(1)])
    assert both["city"] == ["Zurich", "Zurich", "Bern"]
    assert sales.head(1).concat(sales.tail(1)).height == 2
    wide = sales.pivot(index="city", columns="product", values="quantity")
    assert wide.columns == ["city", "apple", "pear"]
    long = wide.melt("city", ["apple", "pear"], variable_name="product", value_name="units")
    assert long.columns == ["city", "product", "units"] and long.height == 6


def test_statistics(sales: molap.DataFrame) -> None:
    counts = sales.value_counts("city")
    assert counts.columns == ["city", "count"] and counts["count"] == [2, 2, 1]
    summary = sales.describe()
    assert summary.columns[:3] == ["name", "type", "count"]
    assert summary.height == 4
    totals = sales.agg("sum(quantity)", top="max(price)")
    assert totals.to_dicts() == [{"quantity": 24, "top": 2.5}]


def test_collect(sales: molap.DataFrame) -> None:
    view = sales.filter("price > 2")
    assert view.collect() == view


def test_output(sales: molap.DataFrame, tmp_path: Path) -> None:
    text = sales.head(2).write_csv()
    assert text is not None and text.replace("\r\n", "\n").startswith("city,product,price,quantity\nZurich,apple,1.5,10")
    sales.write_csv(tmp_path / "out.csv")
    assert molap.read_csv(tmp_path / "out.csv") == sales
    json = sales.head(1).write_json()
    assert json is not None and molap.read_json(json)["city"] == ["Zurich"]
    sales.write_json(tmp_path / "out.json")
    assert molap.read_json(tmp_path / "out.json").height == 5
    sales.write_parquet(tmp_path / "out.parquet")
    assert molap.read_parquet(tmp_path / "out.parquet") == sales
    data = sales.to_parquet()
    assert data[:4] == b"PAR1"
    assert molap.read_parquet(data) == sales
    assert "shape: (5, 4)" in repr(sales)
    assert "Zurich" in str(sales)
    assert "│ Zurich" in str(sales) or "| Zurich" in str(sales)


def test_prints_where_the_output_has_no_borders(sales: molap.DataFrame) -> None:
    """As on Windows into a file, in the code page of the system."""
    import os
    import subprocess
    import sys

    code = "import molap; print(molap.read_csv('city,n\\nZürich,1\\n'))"
    for encoding, border in (("cp1252", "| Zürich"), ("utf-8", "│ Zürich")):
        env = {**os.environ, "PYTHONIOENCODING": encoding}
        done = subprocess.run([sys.executable, "-c", code], env=env, capture_output=True)
        assert done.returncode == 0, done.stderr
        assert border in done.stdout.decode(encoding)


def test_errors(sales: molap.DataFrame) -> None:
    with pytest.raises(molap.MolapError, match="cost"):
        sales.filter("cost > 3")
    with pytest.raises(molap.MolapError):
        sales.select("nope")
    with pytest.raises(molap.MolapError):
        sales["nope"]
    with pytest.raises(molap.MolapError):
        molap.read_csv("/no/such/file.csv")
    with pytest.raises(molap.MolapError):
        molap.read_parquet(b"not parquet")


def test_handles_released(sales: molap.DataFrame) -> None:
    import weakref

    derived = sales.filter("price > 2")
    finalizer = derived._finalizer
    assert finalizer.alive
    ref = weakref.ref(derived)
    del derived
    gc.collect()
    assert ref() is None and not finalizer.alive
    # a frame derived from another stays valid after that other is released
    base = molap.read_csv(CSV)
    view = base.filter("price > 2")
    del base
    gc.collect()
    assert view.height == 2
    for _ in range(2000):
        sales.filter("price > 1").head(1)


def test_interop(sales: molap.DataFrame) -> None:
    pd = pytest.importorskip("pandas")
    pdf = sales.to_pandas()
    assert list(pdf.columns) == sales.columns and math.isnan(pdf["quantity"][3])
    back = molap.from_pandas(pdf)
    assert back["quantity"] == [10, 4, 7, None, 3] or back["quantity"] == [10.0, 4.0, 7.0, None, 3.0]
    assert back["city"] == sales["city"]
    assert molap.from_pandas(pd.DataFrame({"a": [1, 2]}))["a"] == [1, 2]
    pl = pytest.importorskip("polars")
    pldf = sales.to_polars()
    assert pldf["quantity"].to_list() == [10, 4, 7, None, 3]
    assert pldf["quantity"].dtype == pl.Int32
    assert molap.from_polars(pldf) == sales


def test_fill_null_by_type() -> None:
    df = molap.read_csv("a,b,c,s\n1,1.5,true,x\n,,,y\n")
    assert df.dtypes == ["i32", "f64", "bool", "str"]
    assert df.fill_null(2)["a"] == [1, 2]             # an int: molap_fill_null_i64
    assert df.fill_null(2.0, subset="a")["a"] == [1, 2]  # a float of a whole number into an integer column
    with pytest.raises(molap.MolapError, match="2.5"):
        df.fill_null(2.5, subset="a")                 # refused: not a whole number
    assert df.fill_null(7, subset="b")["b"] == [1.5, 7.0]
    filled = df.fill_null(False)                      # a bool fills the boolean columns only
    assert filled["c"] == [True, False] and filled["a"] == [1, None]
    assert df.fill_null({"a": 0, "b": 0.5, "c": True, "s": "?"}).rows()[1] == (0, 0.5, True, "y")
    np = pytest.importorskip("numpy")
    assert df.fill_null(np.int64(3), subset="a")["a"] == [1, 3]
    assert df.fill_null(np.bool_(True), subset="c")["c"] == [True, True]
    with pytest.raises(molap.MolapError, match="fill_null takes"):
        df.fill_null(object(), subset="a")
    with pytest.raises(molap.MolapError, match="fill_null takes"):
        df.select("s").fill_null(None)  # type: ignore[arg-type]
    for subset in ("b", ["a", "b"], []):  # it was ignored
        with pytest.raises(molap.MolapError, match="not both"):
            df.fill_null({"a": 1}, subset=subset)


def test_fill_null_dates() -> None:
    import datetime as dt

    day, at = dt.date(1969, 12, 30), dt.datetime(2026, 3, 1, 8, 30, 0, 123456)
    df = molap.from_dict({"d": [day, None], "t": [None, at], "n": [None, 1]})
    last, before = dt.date(9999, 12, 31), dt.datetime(1, 1, 1, 0, 0, 0, 1)
    # a date fills the dates, a date-time the date-times
    assert df.fill_null(last).to_dict() == {"d": [day, last], "t": [None, at], "n": [None, 1]}
    assert df.fill_null(before).to_dict() == {"d": [day, None], "t": [before, at], "n": [None, 1]}
    both = df.fill_null({"d": last, "t": before})
    assert both.dtypes == df.dtypes and both.to_dict() == {"d": [day, last], "t": [before, at], "n": [None, 1]}
    aware = dt.datetime(2026, 1, 1, 0, 30, tzinfo=dt.timezone(dt.timedelta(hours=1)))
    assert df.fill_null(aware, subset="t")["t"] == molap.from_dict({"t": [aware, at]})["t"]
    assert df.fill_null(aware)["t"][0] == dt.datetime(2025, 12, 31, 23, 30)
    for value, column in ((day, "t"), (at, "d"), (day, "n"), (1, "d")):
        with pytest.raises(molap.MolapError, match=f"'{column}' holds"):
            df.fill_null(value, subset=column)
    np = pytest.importorskip("numpy")
    assert df.fill_null(np.datetime64("2026-01-02"))["d"] == [day, dt.date(2026, 1, 2)]
    assert df.fill_null(np.datetime64("2026-01-02T03:04"))["t"] == [dt.datetime(2026, 1, 2, 3, 4), at]
    pd = pytest.importorskip("pandas")
    assert df.fill_null(pd.Timestamp("2026-01-02 03:04", tz="Europe/Zurich"))["t"] == [dt.datetime(2026, 1, 2, 2, 4), at]
    with pytest.raises(molap.MolapError, match="fill_null takes"):
        df.fill_null(pd.NaT, subset="t")


def test_dates() -> None:
    import datetime as dt

    days = [dt.date(2026, 3, 1), None, dt.date(1969, 12, 31)]
    times = [dt.datetime(2026, 3, 1, 8, 30), dt.datetime(2026, 3, 2, 12, 0, 0, 123456), None]
    df = molap.DataFrame({"day": days, "at": times})
    assert df.dtypes == ["date", "datetime"]
    assert df["day"] == days
    assert df["at"] == times
    # a date-time with a time zone is stored in UTC
    zurich = dt.timezone(dt.timedelta(hours=1))
    aware = molap.DataFrame({"at": [dt.datetime(2026, 3, 1, 9, 30, tzinfo=zurich)]})
    assert aware["at"] == [dt.datetime(2026, 3, 1, 8, 30)]
    # text of ISO dates into dates, filters and functions on them
    sales = molap.read_csv("date,units\n2026-01-05,3\n2026-02-02,8\n,1\n").with_column("date", "TO_DATE(date)")
    assert sales.dtype("date") == "date"
    assert sales["date"] == [dt.date(2026, 1, 5), dt.date(2026, 2, 2), None]
    assert sales.filter("date >= TO_DATE('2026-02-01')")["units"] == [8]
    assert sales.with_column("month", "MONTH(date)")["month"] == [1, 2, None]
    stamped = sales.with_column("t", "TO_DATETIME('2026-01-05T10:15:00')")
    assert stamped.dtype("t") == "datetime" and stamped["t"][0] == dt.datetime(2026, 1, 5, 10, 15)
    # a round trip through Parquet, which keeps date-times to the microsecond
    back = molap.read_parquet(df.to_parquet())
    assert back.dtypes == df.dtypes and back["day"] == days
    assert back["at"] == df["at"]
    assert df.describe()["type"] == ["date", "datetime"]


def test_dates_numpy_pandas_polars() -> None:
    import datetime as dt

    np = pytest.importorskip("numpy")
    built = molap.from_dict({
        "day": np.array(["2026-03-01", "NaT", "2026-03-03"], dtype="datetime64[D]"),
        "at": np.array(["2026-03-01T08:30", "2026-03-02T12:00:00.5"], dtype="datetime64[ms]").repeat([2, 1]),
    })
    assert built.dtypes == ["date", "datetime"]
    assert built["day"] == [dt.date(2026, 3, 1), None, dt.date(2026, 3, 3)]
    assert built["at"][2] == dt.datetime(2026, 3, 2, 12, 0, 0, 500000)
    day = built.to_numpy("day")
    assert day.dtype == np.dtype("datetime64[D]") and np.isnat(day[1]) and str(day[2]) == "2026-03-03"
    assert built.to_numpy("at").dtype == np.dtype("datetime64[us]")
    pd = pytest.importorskip("pandas")
    pdf = built.to_pandas()
    assert pdf["at"].dtype.kind == "M" and pd.isna(pdf["day"][1])
    back = molap.from_pandas(pdf)
    assert back.dtypes == ["datetime", "datetime"] or back.dtypes == ["date", "datetime"]
    assert back["at"] == built["at"]
    assert molap.from_pandas(pd.DataFrame({"t": pd.to_datetime(["2026-03-01 08:30"]).tz_localize("Europe/Zurich")}))["t"] == [
        dt.datetime(2026, 3, 1, 7, 30)
    ]
    pl = pytest.importorskip("polars")
    pldf = built.to_polars()
    assert pldf["day"].dtype == pl.Date and pldf["day"].to_list() == built["day"]
    assert pldf["at"].dtype == pl.Datetime("us")
    assert molap.from_polars(pldf) == built


def test_sql(sales: molap.DataFrame) -> None:
    revenue = sales.sql(
        "SELECT city, SUM(price * quantity) AS revenue, COUNT(*) AS n FROM self GROUP BY city ORDER BY revenue DESC"
    )
    assert revenue.columns == ["city", "revenue", "n"]
    assert revenue["city"] == ["Zurich", "Bern", "Geneva"]
    assert revenue["revenue"][0] == 23.0 and revenue["revenue"][1] == pytest.approx(14.7) and revenue["revenue"][2] is None
    assert revenue["n"] == [2, 2, 1]
    with pytest.raises(molap.MolapError, match="nope"):
        sales.sql("SELECT nope FROM self")
    with pytest.raises(molap.MolapError):
        sales.sql("SELECT city, ROW_NUMBER() OVER () FROM self")


def test_sql_context(sales: molap.DataFrame) -> None:
    cities = molap.read_csv("name,country\nZurich,CH\nBern,CH\nParis,FR\n")
    with molap.SqlContext(sales=sales) as ctx:
        assert ctx.register("cities", cities) is ctx
        del cities
        gc.collect()  # the context keeps the frame
        assert ctx.tables() == ["sales", "cities"] and "cities" in ctx
        joined = ctx.execute(
            "SELECT c.country, SUM(s.quantity) AS units FROM sales s "
            "LEFT JOIN cities c ON s.city = c.name GROUP BY c.country ORDER BY 1"
        )
        assert joined["country"] == ["CH", None] and joined["units"] == [24, None]
        with pytest.raises(molap.MolapError, match="Unknown column 'nope'"):
            ctx.execute("SELECT nope FROM sales")
        assert ctx.unregister("cities") is True
        assert ctx.unregister("cities") is False
        with pytest.raises(molap.MolapError):
            ctx.execute("SELECT * FROM cities")
        assert repr(ctx) == "SqlContext(tables=['sales'])"
    assert ctx.closed and repr(ctx) == "SqlContext(closed)"
    with pytest.raises(molap.MolapError, match="closed"):
        ctx.tables()
    ctx.close()  # twice: nothing
    assert joined.height == 2  # a result outlives its context
    assert molap.SqlContext({"t": sales}).execute("SELECT COUNT(*) AS n FROM t")["n"] == [5]
    assert molap.SqlContext().tables() == []
    for _ in range(2000):  # contexts left to the finalizer
        molap.SqlContext(t=sales).execute("SELECT city FROM t LIMIT 1")


def test_clone(sales: molap.DataFrame) -> None:
    import copy

    clone = sales.clone()
    assert clone == sales and clone._handle != sales._handle
    shallow, deep = copy.copy(sales), copy.deepcopy({"df": sales})["df"]
    del sales, clone
    gc.collect()
    assert shallow.height == 5 and deep.columns == ["city", "product", "price", "quantity"]


def test_builder_released_on_error() -> None:
    class Unprintable:
        def __str__(self) -> str:
            raise ValueError("no text")

    for _ in range(100):
        with pytest.raises(ValueError):
            molap.from_dict({"a": [1, 2], "b": ["x", Unprintable()]})
    assert molap.from_dict({"a": [1, 2]}).height == 2


def test_integers_beyond_64_bits() -> None:
    assert molap.version().startswith(molap.__version__)
    edges = [-(2**63), 2**63 - 1, None]
    assert molap.from_dict({"a": edges})["a"] == edges
    assert molap.from_dict({"a": [2**31 - 1]}).dtypes == ["i32"] and molap.from_dict({"a": [2**31]})["a"] == [2**31]
    for large in (2**63, 2**64, -(2**63) - 1):  # they were the low 64 bits
        with pytest.raises(molap.MolapError, match="64 bits"):
            molap.from_dict({"a": [1, large]})
    df = molap.from_dict({"i": [1, None], "f": [0.5, None]})
    with pytest.raises(molap.MolapError, match="whole number"):
        df.fill_null(2**64 + 7, subset="i")
    assert df.fill_null(2**64, subset="f")["f"] == [0.5, 2.0**64]


def test_character_nul(sales: molap.DataFrame, tmp_path: Path) -> None:
    """The library ends a text at a NUL: the rest was left out, of an expression as of a path."""
    for call in (
        lambda: molap.from_dict({"a": ["x\0y"]}),
        lambda: molap.from_dict({"x\0y": [1]}),
        lambda: molap.read_csv(b"a\nx\0y\nz\n"),
        lambda: molap.read_csv("a,b\n1,2\n", separator="\0"),
        lambda: sales.filter("price > 1\0 AND price > 2"),
        lambda: sales.rename({"city": "x\0y"}),
        lambda: sales.write_csv(str(tmp_path / "x.csv") + "\0y"),
    ):
        with pytest.raises(molap.MolapError, match="character NUL"):
            call()
    assert list(tmp_path.iterdir()) == []
    assert molap.read_json('[{"a": "x\\u0000y"}]')["a"] == ["x\0y"]  # a text that has one is read whole
    with pytest.raises(UnicodeEncodeError):
        molap.from_dict({"a": ["\ud800"]})
    with pytest.raises(TypeError, match="NoneType"):
        sales.select([None])  # type: ignore[list-item]


def test_numbers_of_rows(sales: molap.DataFrame) -> None:
    for n in (2**31, 2**32, 2**64, 2**64 + 1):
        assert sales.head(n).height == sales.tail(n).height == sales.slice(0, n).height == 5
        assert sales.slice(n).height == sales.slice(n, 1).height == 0
        assert sales.to_text(n) == sales.to_text(5)
    for call in (sales.head, sales.tail, sales.slice, sales.to_text, lambda n: sales.slice(1, n)):
        with pytest.raises(molap.MolapError, match="negative"):
            call(-1)  # slice(-1) gave the last row, then all of them
    with pytest.raises(TypeError):
        sales.head(1.5)  # type: ignore[arg-type]


def test_no_column_is_not_all_columns() -> None:
    df = molap.from_dict({"a": [1, None], "b": [None, 2]})
    assert df.fill_null(0, subset=[]) == df
    assert df.drop_nulls([]) == df and df.drop_nulls().height == 0
    for call in (lambda: df.unique([]), lambda: df.melt("a", [])):
        with pytest.raises(molap.MolapError, match="at least one column"):
            call()


def test_rename_at_once() -> None:
    df = molap.from_dict({"a": [1], "b": [2], "c": [3]})
    assert df.rename({"a": "b", "b": "a"}).to_dicts() == [{"b": 1, "a": 2, "c": 3}]
    assert df.rename({"a": "b", "b": "d"}).columns == ["b", "d", "c"]
    assert df.rename({"a": "a"}) == df
    with pytest.raises(molap.MolapError):
        df.rename({"a": "c"})
    for mapping in ({"a": "b", "zz": "a"}, {"a": "x", "zz": "y"}):  # the error showed the names of the steps
        with pytest.raises(molap.MolapError, match="Unknown column 'zz'; the columns are 'a', 'b', 'c'"):
            df.rename(mapping)
    with pytest.raises(molap.MolapError, match="the name 'c' to two columns"):
        df.rename({"a": "c", "b": "a"})


def test_equality() -> None:
    df = molap.from_dict({"a": [1.0, None], "b": [float("nan"), 2.0]})
    assert df == molap.from_dict({"a": [1.0, None], "b": [float("nan"), 2.0]})
    assert df != df.select("b", "a")
    assert df != molap.from_dict({"a": [1.0, float("nan")], "b": [float("nan"), 2.0]})


def test_values_of_other_types() -> None:
    import datetime as dt

    nan = float("nan")
    df = molap.from_dict({"s": ["x", nan], "d": [dt.date(2026, 1, 1), nan], "b": [True, nan], "y": [b"ab", "é"], "f": [1, nan]})
    assert df.dtypes == ["str", "date", "bool", "str", "f64"]
    assert df.rows()[0] == ("x", dt.date(2026, 1, 1), True, "ab", 1.0)
    assert df.rows()[1][:4] == (None, None, None, "é") and math.isnan(df["f"][1])
    assert molap.from_dict({"m": [True, 2], "e": [1, "a"]}).to_dict() == {"m": ["True", "2"], "e": ["1", "a"]}
    assert molap.from_records({"a": i} for i in range(3))["a"] == [0, 1, 2]
    with pytest.raises(molap.MolapError, match="not given as a list"):
        molap.from_dict({"a": "abc"})


def test_numpy_arrays() -> None:
    import datetime as dt

    np = pytest.importorskip("numpy")

    def column(values: object) -> tuple:
        df = molap.from_dict({"a": values})
        return df.dtypes[0], df["a"]

    for dtype in ("i1", "u1", "i2", "u2", "i4", ">i4"):
        assert column(np.array([1, 100], dtype=dtype)) == ("i32", [1, 100])
    for dtype in ("u4", "i8", "u8", ">u8"):
        assert column(np.array([1, 2**32 - 1], dtype=dtype)) == ("i64", [1, 2**32 - 1])
    for dtype in ("f2", "f4", "f8", "g"):
        assert column(np.array([0.5, 2], dtype=dtype)) == ("f64", [0.5, 2.0])
    with pytest.raises(molap.MolapError, match="9223372036854775808"):
        column(np.array([1, 2**63], dtype="u8"))
    for values in (np.arange(6).reshape(2, 3), np.array([["a"], ["b"]]), np.array(1)):  # the first two of six
        with pytest.raises(molap.MolapError, match="one dimension"):
            column(values)
    assert column(np.arange(6)[::-2]) == ("i64", [5, 3, 1])
    # the values under a mask are nulls
    assert column(np.ma.array([1, 2, 3], mask=[0, 1, 0])) == ("i64", [1, None, 3])
    assert column(np.ma.array(np.array([1, 2**64 - 1], dtype="u8"), mask=[0, 1])) == ("i64", [1, None])
    assert column(np.ma.array(["a", "b"], mask=[0, 1])) == ("str", ["a", None])
    assert column([1, np.ma.masked]) == ("i32", [1, None])  # it was the text "--"
    assert column([np.ma.masked, 0.5]) == ("f64", [None, 0.5])
    # NumPy's scalars in a list or an array of objects, which were text
    assert column([np.int64(1), None]) == ("i32", [1, None])
    assert column([np.float32(1.5), 2]) == ("f64", [1.5, 2.0])
    assert column([np.bool_(True)]) == ("bool", [True])
    assert column(np.array([np.int64(1), np.nan], dtype=object)) == ("i32", [1, None])
    assert column([np.datetime64("2026-03-01"), np.datetime64("NaT", "D")]) == ("date", [dt.date(2026, 3, 1), None])
    assert column([np.timedelta64(5, "ns")]) == column(np.array([5], dtype="m8[ns]")) == ("str", ["5 nanoseconds"])
    assert column(np.array([b"ab"])) == ("str", ["ab"])
    # dates: every unit, and the limits
    last = np.array(["9999-12-31T23:59:59"], dtype="M8[s]")
    assert column(last) == ("datetime", [dt.datetime(9999, 12, 31, 23, 59, 59)])
    assert column(np.array([-(2**63) + 1], dtype="M8[ns]")) == ("datetime", [dt.datetime(1677, 9, 21, 0, 12, 43, 145224)])
    assert column(np.array(["1969-12-31T23:59:59.999999999"], dtype="M8[ns]"))[1] == [dt.datetime(1969, 12, 31, 23, 59, 59, 999999)]
    for unit in ("Y", "D", "h", "s"):  # they were 1970-01-01
        with pytest.raises(molap.MolapError, match="1 to 9999"):
            column(np.array([2**60], dtype=f"M8[{unit}]"))
    with pytest.raises(molap.MolapError, match="1 to 9999"):
        column([np.datetime64(2**40, "D")])
    with pytest.raises(molap.MolapError, match="rows"):
        column(np.broadcast_to(np.uint8(1), 2**32 + 1))  # a frame of one row


def test_large_integers_with_nulls() -> None:
    """A float has 53 bits: identifiers of more digits became others."""
    values = [2**60 + 1, None, -5]
    df = molap.from_dict({"id": values})
    np = pytest.importorskip("numpy")
    array = df.to_numpy("id")
    assert array.dtype == object and array.tolist() == values
    assert molap.from_dict({"id": [2**53, None]}).to_numpy("id").dtype == np.float64
    pytest.importorskip("pandas")
    pdf = df.to_pandas()
    assert str(pdf["id"].dtype) == "Int64" and pdf["id"][0] == 2**60 + 1
    assert molap.from_pandas(pdf) == df
    pytest.importorskip("polars")
    assert df.to_polars()["id"].to_list() == values and molap.from_polars(df.to_polars()) == df


def test_pandas_series() -> None:
    import datetime as dt

    pd = pytest.importorskip("pandas")

    def column(values: object, dtype: object = None) -> tuple:
        series = pd.Series(values, dtype=dtype)
        df = molap.from_pandas(pd.DataFrame({"a": series}))
        assert molap.from_dict({"a": series}) == df  # a Series in a dict was text: "1", "<NA>"
        return df.dtypes[0], df["a"]

    nat = pd.NaT
    assert column([1, None], "Int64") == ("i64", [1, None])
    assert column([2**60 + 1, None], "Int64") == ("i64", [2**60 + 1, None])
    assert column([1, None], "Int16") == ("i32", [1, None])
    assert column([1.5, None], "Float64") == ("f64", [1.5, None])
    assert column([True, None], "boolean") == ("bool", [True, None])
    # the type of a column without values
    assert column([None, None], "Int64") == ("i64", [None, None])
    assert column([None], "boolean") == ("bool", [None])
    assert column([None], "float64") == ("f64", [None])
    assert column([nat], "datetime64[ns]") == ("datetime", [None])
    assert column([], "datetime64[ns, UTC]") == ("datetime", [])
    zurich = pd.Series(pd.to_datetime(["2026-03-01 08:30", None])).dt.tz_localize("Europe/Zurich")
    assert column(zurich) == ("datetime", [dt.datetime(2026, 3, 1, 7, 30), None])
    assert column(pd.Categorical(["a", None])) == ("str", ["a", None])
    with pytest.raises(molap.MolapError, match="64 bits"):
        column([2**64 - 1], "uint64")
    for names in (["a", "a"], [1, "1"]):  # the second alone was kept
        with pytest.raises(molap.MolapError, match="Two columns"):
            molap.from_pandas(pd.DataFrame([[1, 2]], columns=names))
    assert molap.from_dict({"a": [1, pd.NA], "t": [dt.datetime(2026, 1, 1), nat]}).to_dict() == {
        "a": [1, None], "t": [dt.datetime(2026, 1, 1), None]
    }


def test_arrow() -> None:
    import datetime as dt

    pa = pytest.importorskip("pyarrow")
    pd = pytest.importorskip("pandas")

    def column(values: list, dtype: object) -> tuple:
        df = molap.from_pandas(pd.DataFrame({"a": pd.Series(values, dtype=dtype)}))
        return df.dtypes[0], df["a"]

    assert column([1, None], "int64[pyarrow]") == ("i64", [1, None])
    assert column([True, None], "bool[pyarrow]") == ("bool", [True, None])
    assert column([dt.date(2026, 1, 1), None], "date32[pyarrow]") == ("date", [dt.date(2026, 1, 1), None])
    assert column([dt.datetime(2026, 1, 1), None], "timestamp[us][pyarrow]") == ("datetime", [dt.datetime(2026, 1, 1), None])
    assert column([], "timestamp[ns][pyarrow]") == ("datetime", [])
    assert column([None], "timestamp[s][pyarrow]") == ("datetime", [None])
    zurich = pd.ArrowDtype(pa.timestamp("ms", "Europe/Zurich"))
    noon = dt.datetime(2026, 1, 1, 12, tzinfo=dt.timezone.utc)
    assert column([noon, None], zurich) == ("datetime", [dt.datetime(2026, 1, 1, 12), None])
    assert molap.from_dict({"a": pa.array([1, None])})["a"] == [1, None]


def test_polars_series() -> None:
    import datetime as dt

    pl = pytest.importorskip("polars")

    def column(values: list, dtype: object) -> tuple:
        series = pl.Series("a", values, dtype=dtype)
        df = molap.from_polars(pl.DataFrame([series]))
        assert molap.from_dict({"a": series}) == df
        return df.dtypes[0], df["a"]

    for dtype, kind in ((pl.Int64, "i64"), (pl.Int16, "i32"), (pl.Float32, "f64"), (pl.Boolean, "bool"), (pl.Date, "date"),
                        (pl.Datetime("ms"), "datetime"), (pl.Datetime("us", "UTC"), "datetime"), (pl.String, "str")):
        assert column([], dtype) == (kind, [])
        assert column([None], dtype) == (kind, [None])  # all were text
    assert column([2**60 + 1, None], pl.Int64) == ("i64", [2**60 + 1, None])
    assert column([float("nan"), None], pl.Float64)[1][1] is None
    for name in ("Int128", "UInt128"):
        if hasattr(pl, name):  # not in the older versions
            assert column([5], getattr(pl, name)) == ("i64", [5])
    at = dt.datetime(2026, 1, 1, 12, tzinfo=dt.timezone.utc)
    assert column([at, None], pl.Datetime("us", "Europe/Zurich")) == ("datetime", [dt.datetime(2026, 1, 1, 12), None])
    for values in ([2**64 - 1], [2**64 - 1, None]):  # they were -1
        with pytest.raises(molap.MolapError, match="64 bits"):
            column(values, pl.UInt64)


def test_paths_that_are_not_ascii(sales: molap.DataFrame, tmp_path: Path) -> None:
    folder = tmp_path / "Zürich 日本 \U0001f600"
    folder.mkdir()
    for kind in ("csv", "json", "parquet"):
        file = folder / f"é.{kind}"
        getattr(sales, f"write_{kind}")(file)
        read = getattr(molap, f"read_{kind}")
        assert file.exists() and read(file) == read(str(file)) == sales


def test_not_pickled(sales: molap.DataFrame) -> None:
    """A copy of the address of the frame crashed the process it was sent to."""
    import pickle

    for protocol in range(pickle.HIGHEST_PROTOCOL + 1):
        with pytest.raises(TypeError, match="to_parquet"):
            pickle.dumps(sales, protocol)


def test_threads(sales: molap.DataFrame) -> None:
    from concurrent.futures import ThreadPoolExecutor

    def work(k: int) -> None:
        for i in range(100):
            with pytest.raises(molap.MolapError, match=f"none_{k}_{i}"):  # the error of this thread
                sales.filter(f"none_{k}_{i} > 1")
            assert molap.from_dict({"a": [k] * 10}).filter(f"a = {k}")["a"] == [k] * 10

    with ThreadPoolExecutor(8) as pool:
        list(pool.map(work, range(16)))


def test_forked_process() -> None:
    """A call in a forked process waited for ever for the threads of the library."""
    import os
    import subprocess
    import sys

    if not hasattr(os, "fork"):
        pytest.skip("no fork on this system")
    code = (
        "import gc, os, signal, sys, molap\n"
        "if 'used' in sys.argv: df = molap.from_dict({'a': [1]})\n"
        "pid = os.fork()\n"
        "if pid:\n"
        "    sys.exit(os.waitstatus_to_exitcode(os.waitpid(pid, 0)[1]))\n"
        "signal.alarm(30)\n"
        "try: assert molap.from_dict({'a': [1]}).filter('a = 1').height == 1\n"
        "except molap.MolapError as e: print(e)\n"
        "df = None\n"
        "gc.collect()\n"
    )
    for argument, expected in (("used", "'spawn'"), ("first", "")):
        done = subprocess.run([sys.executable, "-c", code, argument], capture_output=True, text=True, timeout=60)
        assert done.returncode == 0, done.stderr
        assert expected in done.stdout and bool(done.stdout) == bool(expected)
