# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule JoinsTest do
  use Examples.Case

  setup do
    # tag::cantons[]
    cantons =
      Molap.new!(
        city: ["Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Winterthur"],
        canton: ["ZH", "GE", "BE", "VD", "BS", "ZH"]
      )
    # end::cantons[]
    {:ok, sales: Molap.read_csv!("sales.csv"), cantons: cantons}
  end

  test "inner and left", %{sales: sales, cantons: cantons} do
    # tag::inner-left[]
    inner = Molap.join!(sales, cantons, "city")                 # Lucerne is not in the cantons: its sale left out
    left = Molap.join!(sales, cantons, "city", how: :left)      # every sale, the canton of Lucerne nil
    full = Molap.join!(sales, cantons, "city", how: :full)      # and Winterthur, without sales
    # end::inner-left[]
    assert Molap.height(inner) == 11
    assert Molap.height(left) == 12
    assert Molap.height(full) == 13
    assert Molap.column!(left, "canton") |> Enum.at(9) == nil
  end

  test "semi and anti", %{sales: sales, cantons: cantons} do
    # tag::semi-anti[]
    in_cantons = Molap.join!(sales, cantons, "city", how: :semi)    # the sales of a city in the cantons
    elsewhere = Molap.join!(sales, cantons, "city", how: :anti)     # the others
    # end::semi-anti[]
    assert Molap.height(in_cantons) == 11
    assert Molap.column!(elsewhere, "city") == ["Lucerne"]
  end

  test "collisions", %{sales: sales} do
    # tag::collisions[]
    targets = Molap.new!(city: ["Zurich", "Geneva"], units: [20, 15])
    # a column of the right frame with the name of one of the left gets a suffix ("_right" by default)
    vs_target = Molap.join!(sales, targets, "city", suffix: "_target")
    # end::collisions[]
    assert Molap.names(vs_target) == ["date", "region", "city", "product", "units", "price", "units_target"]
    assert Molap.height(vs_target) == 5
  end

  test "different names", %{sales: sales, cantons: cantons} do
    # tag::join-columns[]
    places = Molap.rename!(cantons, "city", "place")
    joined = Molap.join!(sales, places, "city", right_on: "place", how: :left)
    # end::join-columns[]
    assert Molap.height(joined) == 12
    assert Molap.column!(joined, "canton") |> hd() == "ZH"
  end
end
