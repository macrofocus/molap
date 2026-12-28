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
