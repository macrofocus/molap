# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule MissingValuesTest do
  use Examples.Case

  setup do
    # tag::data[]
    readings =
      Molap.new!(
        station: ["Zurich", "Bern", "Basel", "Geneva"],
        temperature: [3.5, nil, :nan, 6.0],
        rain: [1.2, 0.0, nil, 2.4]
      )
    # end::data[]
    {:ok, readings: readings}
  end

  test "drop", %{readings: readings} do
    # tag::drop[]
    with_temperature = Molap.drop_nulls!(readings, "temperature")    # Basel's NaN kept: it is a number
    complete = Molap.drop_nulls!(readings)                           # a nil in any column: dropped
    # end::drop[]
    assert Molap.height(with_temperature) == 3
    assert Molap.column!(complete, "station") == ["Zurich", "Geneva"]
  end

  test "fill", %{readings: readings} do
    # tag::fill[]
    zeros = Molap.fill_null!(readings, "rain", 0.0)
    known = readings |> Molap.column!("temperature") |> Enum.filter(&is_float/1)   # nil and :nan left out
    average = Enum.sum(known) / length(known)                                       # 4.75
    filled = Molap.fill_null!(readings, "temperature", average)                     # the NaN stays
    # end::fill[]
    assert Molap.column!(zeros, "rain") |> Enum.at(2) == 0.0
    assert average == 4.75
    assert Molap.column!(filled, "temperature") == [3.5, 4.75, :nan, 6.0]
  end

  test "statistics", %{readings: readings} do
    # tag::statistics-skip[]
    # statistics leave the nulls out; NaN is a number, which makes them NaN
    stats = Molap.group_by!(readings, [], ["sum(rain) as rain", "mean(temperature) as temperature"])
    Molap.to_columns!(stats)          # %{"rain" => [3.6], "temperature" => [:nan]}
    # end::statistics-skip[]
    %{"rain" => [rain], "temperature" => [temperature]} = Molap.to_columns!(stats)
    assert_in_delta rain, 3.6, 1.0e-9
    assert temperature == :nan
  end
end
