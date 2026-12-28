# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""SQL: a query on one frame, a context of several frames, joins."""
import pytest

import molap


@pytest.fixture
def sales():
    return molap.read_csv("sales.csv")


def test_query(sales):
    # tag::sql-query[]
    # the frame is the table "self"
    by_city = sales.sql("""
        SELECT city, SUM(units) AS units, SUM(units * price) AS revenue
        FROM self
        GROUP BY city
        ORDER BY revenue DESC
    """)
    # city     | units | revenue
    # Zurich   | 15    | 10550.0
    # Geneva   | 16    | 9380.0
    # Basel    | 10    | 7600.0
    # Lausanne | 6     | 5000.0
    # Bern     | 5     | 3120.0
    # Lucerne  | 3     | 1950.0
    # end::sql-query[]
    assert by_city.columns == ["city", "units", "revenue"]
    assert by_city["city"] == ["Zurich", "Geneva", "Basel", "Lausanne", "Bern", "Lucerne"]
    assert by_city["units"] == [15, 16, 10, 6, 5, 3]
    assert by_city["revenue"] == [10550.0, 9380.0, 7600.0, 5000.0, 3120.0, 1950.0]


def test_context(sales):
    # tag::sql-context[]
    cantons = molap.DataFrame({
        "city": ["Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Lucerne"],
        "canton": ["ZH", "GE", "BE", "VD", "BS", "LU"],
        "population": [1_620_000, 520_000, 1_060_000, 840_000, 200_000, 420_000],
    })
    # frames registered under names, the tables of the queries; released at the end of the with block
    with molap.SqlContext(sales=sales, cantons=cantons) as ctx:
        print(ctx.tables())   # ['sales', 'cantons']
        orders = ctx.execute("SELECT region, COUNT(*) AS orders FROM sales GROUP BY region ORDER BY region")
        # region  | orders
        # Central | 3
        # East    | 3
        # North   | 2
        # West    | 4
        # end::sql-context[]
        assert ctx.tables() == ["sales", "cantons"]
        assert orders["region"] == ["Central", "East", "North", "West"]
        assert orders["orders"] == [3, 3, 2, 4]

        # tag::sql-join[]
        revenue = ctx.execute("""
            SELECT c.canton, SUM(s.units * s.price) AS revenue
            FROM sales s JOIN cantons c ON s.city = c.city
            GROUP BY c.canton
            ORDER BY revenue DESC
            LIMIT 3
        """)
        # canton | revenue
        # ZH     | 10550.0
        # GE     | 9380.0
        # BS     | 7600.0
        # end::sql-join[]
        assert revenue["canton"] == ["ZH", "GE", "BS"]
        assert revenue["revenue"] == [10550.0, 9380.0, 7600.0]


def test_errors(sales):
    with pytest.raises(molap.MolapError) as error:
        sales.sql("SELECT city, SUM(units) FROM self GROUP BY")
    assert str(error.value)


def test_networks():
    # tag::sql-networks[]
    staff = molap.DataFrame({
        "name": ["Ada", "Bo", "Cy", "Di"],
        "boss": [None, "Ada", "Ada", "Bo"],
        "salary": [200, 120, 110, 90],
    })
    # the salaries of each and all those below, at any depth
    totals = staff.sql("""
        SELECT d.ancestor AS name, SUM(s.salary) AS salaries
        FROM descendants(self, 'name', 'boss', include_self => TRUE) d
        JOIN self s ON d.descendant = s.name
        GROUP BY d.ancestor
        ORDER BY salaries DESC, name
    """)
    # name | salaries
    # Ada  | 520
    # Bo   | 210
    # Cy   | 110
    # Di   | 90
    # end::sql-networks[]
    assert totals["name"] == ["Ada", "Bo", "Cy", "Di"]
    assert totals["salaries"] == [520, 210, 110, 90]
