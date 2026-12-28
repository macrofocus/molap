# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# MOLAP (the Elixir binding over libmolap) against Explorer (Polars), as benchmark/languages/README.md says: the
# twelve operations on build/dataframe-benchmark/dataset.csv, each result materialised and checked against MOLAP's, the
# median of 5 runs after 2 warm-ups, written to benchmark/results/languages/elixir-explorer.json.
#
#   cd benchmark/languages/elixir && MIX_ENV=prod mix run bench.exs       (MOLAP_LIB to use another libmolap)
require Explorer.DataFrame, as: DF
alias Explorer.Series

defmodule Bench do
  @warmup 2
  @runs 5

  def root do
    Path.expand("../../..", __DIR__)
  end

  # the median wall-clock time of the runs in milliseconds, the memory of each result released before the next
  def median(fun) do
    for _ <- 1..@warmup, do: fun.()
    :erlang.garbage_collect()

    times =
      for _ <- 1..@runs do
        start = System.monotonic_time(:nanosecond)
        result = fun.()
        elapsed = (System.monotonic_time(:nanosecond) - start) / 1.0e6
        _ = result
        :erlang.garbage_collect()
        elapsed
      end

    times |> Enum.sort() |> Enum.at(div(@runs, 2))
  end

  def compare(results, name, molap, other) do
    m = median(molap)
    o = median(other)
    IO.puts(:io_lib.format("~-24s MOLAP ~9.2f ms   Explorer ~9.2f ms   ~7.2fx", [name, m, o, o / m]))
    results ++ [%{name: name, molap_ms: round_ms(m), other_ms: round_ms(o)}]
  end

  def round_ms(ms) when ms >= 100, do: Float.round(ms, 1)
  def round_ms(ms) when ms >= 1, do: Float.round(ms, 2)
  def round_ms(ms), do: Float.round(ms, 3)

  def check(what, expected, actual) do
    if expected != actual, do: raise("#{what}: #{inspect(expected, limit: 5)} != #{inspect(actual, limit: 5)}")
  end

  def close(what, expected, actual) do
    if abs(expected - actual) > 1.0e-6 * max(1, abs(expected)), do: raise("#{what}: #{expected} != #{actual}")
  end

  # the aggregates of each group, as a map of category to value
  def molap_groups(df, column) do
    c = Molap.to_columns!(df)
    Enum.zip(c["category"], c[column]) |> Map.new()
  end

  def explorer_groups(df, column) do
    Enum.zip(Series.to_list(df["category"]), Series.to_list(df[column])) |> Map.new()
  end

  def check_groups(what, molap, other) do
    check("#{what}: groups", map_size(molap), map_size(other))
    Enum.each(molap, fn {k, v} -> close("#{what}: #{k}", v, other[k]) end)
  end

  def command(cmd, args) do
    {out, 0} = System.cmd(cmd, args)
    String.trim(out)
  end
end

root = Bench.root()
dataset = Path.join([root, "build", "dataframe-benchmark", "dataset.csv"])

unless File.exists?(dataset) do
  IO.puts("#{dataset} missing: writing it with make_dataset.py")
  System.cmd("python3", [Path.join([root, "molap", "benchmark", "languages", "make_dataset.py"])])
end

tmp = Path.join(System.tmp_dir!(), "molap-elixir-bench-#{System.unique_integer([:positive])}")
File.mkdir_p!(tmp)
explorer_version = Application.spec(:explorer, :vsn) |> to_string()
IO.puts("MOLAP #{Molap.version()}, Explorer #{explorer_version}, Elixir #{System.version()}, OTP #{System.otp_release()}")

r = []

# ---- Read CSV ---------------------------------------------------------------------------------------------------------

r = Bench.compare(r, "Read CSV", fn -> Molap.read_csv!(dataset) end, fn -> DF.from_csv!(dataset) end)
m = Molap.read_csv!(dataset)
e = DF.from_csv!(dataset)
rows = Molap.height(m)
Bench.check("Read CSV: rows", rows, DF.n_rows(e))
Bench.check("Read CSV: types of MOLAP", %{"id" => "i32", "category" => "str", "value" => "f64", "qty" => "i32"}, Molap.dtypes(m))

names = for i <- 0..999, do: "cat-#{i}"
regions = for i <- 0..999, do: "region-#{rem(i, 10)}"
weights = for i <- 0..999, do: i / 1000.0
mc = Molap.new!(category: names, region: regions, weight: weights)
ec = DF.new(category: names, region: regions, weight: weights)

# ---- Filter -----------------------------------------------------------------------------------------------------------

molap_filter = fn -> m |> Molap.filter("value > 0.5") |> Molap.collect!() end
explorer_filter = fn -> DF.filter(e, value > 0.5) end
r = Bench.compare(r, "Filter", molap_filter, explorer_filter)
Bench.check("Filter: rows", Molap.height(molap_filter.()), DF.n_rows(explorer_filter.()))

# ---- Computed column --------------------------------------------------------------------------------------------------

molap_amount = fn -> m |> Molap.with_column("amount", "value * qty") |> Molap.collect!() end
explorer_amount = fn -> DF.mutate(e, amount: value * qty) end
r = Bench.compare(r, "Computed column", molap_amount, explorer_amount)
Bench.close("Computed column: sum", Molap.column!(molap_amount.(), "amount") |> Enum.sum(), Series.sum(explorer_amount.()["amount"]))

# ---- Sorts ------------------------------------------------------------------------------------------------------------

molap_by_value = fn -> m |> Molap.sort("value") |> Molap.collect!() end
explorer_by_value = fn -> DF.sort_by(e, value) end
r = Bench.compare(r, "Sort by value", molap_by_value, explorer_by_value)
Bench.check("Sort by value: values", Molap.column!(molap_by_value.(), "value"), Series.to_list(explorer_by_value.()["value"]))

# Polars' sort is not stable by default: stable: true, as MOLAP's
molap_by_category = fn -> m |> Molap.sort("category") |> Molap.collect!() end
explorer_by_category = fn -> DF.sort_by(e, category, stable: true) end
r = Bench.compare(r, "Sort by category", molap_by_category, explorer_by_category)
Bench.check("Sort by category: ids", Molap.column!(molap_by_category.(), "id"), Series.to_list(explorer_by_category.()["id"]))

# ---- Groups -----------------------------------------------------------------------------------------------------------

molap_sum = fn -> m |> Molap.group_by("category", "sum(value)") |> Molap.collect!() end
explorer_sum = fn -> e |> DF.group_by("category") |> DF.summarise(value: sum(value)) end
r = Bench.compare(r, "Group by, sum", molap_sum, explorer_sum)
Bench.check_groups("Group by, sum", Bench.molap_groups(molap_sum.(), "value"), Bench.explorer_groups(explorer_sum.(), "value"))

molap_three = fn ->
  m |> Molap.group_by("category", ["sum(value) as sum", "mean(qty) as mean", "count() as count"]) |> Molap.collect!()
end

explorer_three = fn ->
  e |> DF.group_by("category") |> DF.summarise(sum: sum(value), mean: mean(qty), count: size(qty))
end

r = Bench.compare(r, "Group by, 3 aggregates", molap_three, explorer_three)

for column <- ["sum", "mean", "count"] do
  Bench.check_groups("Group by, 3 aggregates: #{column}", Bench.molap_groups(molap_three.(), column), Bench.explorer_groups(explorer_three.(), column))
end

# ---- Join -------------------------------------------------------------------------------------------------------------

molap_join = fn -> m |> Molap.join(mc, "category") |> Molap.collect!() end
explorer_join = fn -> DF.join(e, ec, on: "category", how: :inner) end
r = Bench.compare(r, "Join", molap_join, explorer_join)
Bench.check("Join: rows", Molap.height(molap_join.()), DF.n_rows(explorer_join.()))
Bench.close("Join: weight", Molap.column!(molap_join.(), "weight") |> Enum.sum(), Series.sum(explorer_join.()["weight"]))

# ---- Filter, group by -------------------------------------------------------------------------------------------------

molap_fg = fn -> m |> Molap.filter("value > 0.5") |> Molap.group_by("category", "sum(qty)") |> Molap.collect!() end
explorer_fg = fn -> e |> DF.filter(value > 0.5) |> DF.group_by("category") |> DF.summarise(qty: sum(qty)) end
r = Bench.compare(r, "Filter, group by", molap_fg, explorer_fg)
Bench.check_groups("Filter, group by", Bench.molap_groups(molap_fg.(), "qty"), Bench.explorer_groups(explorer_fg.(), "qty"))

# ---- Unique -----------------------------------------------------------------------------------------------------------

molap_unique = fn -> m |> Molap.unique("category") |> Molap.select("category") |> Molap.collect!() end
explorer_unique = fn -> Series.distinct(e["category"]) end
r = Bench.compare(r, "Unique", molap_unique, explorer_unique)
unique = Molap.column!(molap_unique.(), "category") |> MapSet.new()
Bench.check("Unique: count", 1000, MapSet.size(unique))
Bench.check("Unique", unique, explorer_unique.() |> Series.to_list() |> MapSet.new())

# ---- Value counts -----------------------------------------------------------------------------------------------------

molap_counts = fn -> m |> Molap.value_counts("category") |> Molap.collect!() end
explorer_counts = fn -> Series.frequencies(e["category"]) end
r = Bench.compare(r, "Value counts", molap_counts, explorer_counts)
mcounts = Molap.to_columns!(molap_counts.())
ecounts = explorer_counts.()
Bench.check("Value counts", Enum.zip(mcounts["category"], mcounts["count"]) |> Map.new(),
  Enum.zip(Series.to_list(ecounts["values"]), Series.to_list(ecounts["counts"])) |> Map.new())

# ---- Write CSV --------------------------------------------------------------------------------------------------------

mf = Path.join(tmp, "molap.csv")
ef = Path.join(tmp, "explorer.csv")
r = Bench.compare(r, "Write CSV", fn -> :ok = Molap.write_csv(m, mf) end, fn -> :ok = DF.to_csv(e, ef) end)
lines = fn f -> f |> File.stream!() |> Enum.count() end
Bench.check("Write CSV: lines of MOLAP", rows + 1, lines.(mf))
Bench.check("Write CSV: lines of Explorer", rows + 1, lines.(ef))
File.rm_rf!(tmp)

# ---- the results ------------------------------------------------------------------------------------------------------

cores = System.schedulers_online()

target = System.get_env("MOLAP_BENCHMARK_TARGET", "macosArm64")

machine =
  System.get_env("MOLAP_BENCHMARK_MACHINE") ||
  "#{Bench.command("sysctl", ["-n", "machdep.cpu.brand_string"])}, #{Bench.command("sysctl", ["-n", "hw.ncpu"])} cores, " <>
    "macOS #{Bench.command("sw_vers", ["-productVersion"])}"

notes =
  "Elixir #{System.version()} on Erlang/OTP #{System.otp_release()} (#{cores} schedulers); MOLAP #{Molap.version()} through its C " <>
    "library (libmolap, Kotlin/Native, #{target}) and the Elixir binding (bindings/elixir, a NIF on the dirty CPU " <>
    "schedulers); Explorer #{explorer_version} (its precompiled Polars NIF, eager data frames) on its defaults, Polars on all cores. " <>
    "Median of 5 runs after 2 warm-ups, wall clock measured in Elixir, the cost of crossing into the NIFs included. Every result " <>
    "materialised (MOLAP's views with collect; Explorer's eager frames are) and checked against MOLAP's: sizes, sums, the sorted " <>
    "values, the ids of the rows sorted by category, the aggregates of every group, the distinct values and their counts. " <>
    "Sort by category: Explorer with stable: true (Polars' sort is not stable by default), as MOLAP's. Group by, 3 aggregates: " <>
    "sum, mean and size in one summarise. Unique: MOLAP's distinct rows of category, then the column; Explorer's Series.distinct. " <>
    "Value counts: Explorer's Series.frequencies. MOLAP works on several threads at reading and writing CSV, the group-bys, the join, the distinct values and the value counts (from 131,072 rows), and at copying its views into columns; on one core otherwise."

json = %{
  language: "Elixir",
  library: "Explorer",
  machine: machine,
  date: Date.utc_today() |> Date.to_iso8601(),
  rows: rows,
  title: "Elixir: MOLAP vs Explorer",
  source: "benchmark/languages/elixir (MIX_ENV=prod mix run bench.exs)",
  notes: notes,
  operations: r
}

# the keys in the order of the README
order = ~w(language library machine date rows title source notes operations)a

text =
  "{\n" <>
    Enum.map_join(order, ",\n", fn key ->
      value = json[key]

      encoded =
        if key == :operations do
          "[\n" <>
            Enum.map_join(value, ",\n", fn op ->
              ~s(    { "name": #{inspect(op.name)}, "molap_ms": #{op.molap_ms}, "other_ms": #{op.other_ms} })
            end) <> "\n  ]"
        else
          JSON.encode!(value)
        end

      ~s(  "#{key}": #{encoded})
    end) <> "\n}\n"

output = Path.join([root, "molap", "benchmark", "results", "languages", "elixir-explorer.json"])
File.write!(output, text)
IO.puts("wrote #{output}")
