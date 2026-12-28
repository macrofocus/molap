# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule Molap do
  @moduledoc """
  MOLAP for Elixir: data frames held by MOLAP's C library (libmolap), through a NIF.

  Every operation returns `{:ok, frame}` or `{:error, message}`, and takes a `Molap.DataFrame` or such a tuple as
  its first argument, so that operations pipe and the first error passes through:

      Molap.read_csv("sales.csv")
      |> Molap.filter("units > 4")
      |> Molap.group_by(["region"], ["sum(units) as units", "count()"])
      #=> {:ok, #Molap.DataFrame<...>}

  Each has a bang variant (`filter!/2`…) that returns the frame and raises `Molap.Error`. Expressions are in
  MOLAP's language: `"price > 100 AND city = 'Zurich'"`, `"units * price"`, `"IF units >= 5 THEN 'large' ELSE 'small'"`.
  A frame derived from another is a view where MOLAP has one (filters, sorts, computed columns are not copied), and
  stays valid when the other is collected.

  SQL queries a frame with `sql/2` (the frame is the table `self`), or several frames registered in a
  `Molap.SQLContext`. Dates are `Date` and date-times `NaiveDateTime`, in and out.
  """

  alias Molap.{DataFrame, Native}

  @type frame :: DataFrame.t()
  @type input :: frame | {:ok, frame} | {:error, String.t()}
  @type result :: {:ok, frame} | {:error, String.t()}
  @type names :: String.t() | atom | [String.t() | atom]

  @doc "The version of MOLAP's C library."
  @spec version() :: String.t()
  def version, do: unwrap!(Native.version())

  # ---- reading ------------------------------------------------------------------------------------------------------

  @doc "Reads a CSV file, its first line the names of the columns, the types inferred. Option: `delimiter: \",\"`."
  @spec read_csv(Path.t(), keyword) :: result
  def read_csv(path, opts \\ []), do: wrap(Native.read_csv_file(path, delimiter(opts)))

  @doc "Reads CSV text, its first line the names of the columns, the types inferred. Option: `delimiter: \",\"`."
  @spec load_csv(String.t(), keyword) :: result
  def load_csv(text, opts \\ []), do: wrap(Native.read_csv(text, delimiter(opts)))

  @doc "Reads a JSON array of objects (nested objects as `a.b` columns)."
  @spec load_json(String.t()) :: result
  def load_json(text), do: wrap(Native.read_json(text))

  @doc "Reads a Parquet file."
  @spec read_parquet(Path.t()) :: result
  def read_parquet(path), do: wrap(Native.read_parquet_file(path))

  @doc "Reads the bytes of a Parquet file."
  @spec load_parquet(binary) :: result
  def load_parquet(bytes) when is_binary(bytes), do: wrap(Native.read_parquet(bytes))

  @doc """
  A frame of columns: a keyword list, a list of `{name, values}` or a map (the order of a map is that of its keys).
  The type of a column is inferred from its values (`nil` for a missing value): floats (or integers and floats, or
  `:nan`, `:infinity`) give `f64`, integers `i64`, booleans `bool`, binaries `str`, `Date`s `date` and
  `NaiveDateTime`s `datetime` (a `DateTime` is taken in UTC, its zone dropped). Give `{type, values}` to choose it:
  `:f64`, `:i32`, `:i64`, `:bool`, `:str`, `:date` or `:datetime`.

      Molap.new(city: ["Zurich", "Geneva"], population: {:i32, [443_037, 209_061]}, area: [87.88, 15.93])
  """
  @spec new(keyword | map | [{String.t() | atom, list | {atom, list}}]) :: result
  def new(columns) do
    specs =
      Enum.map(columns, fn {name, values} ->
        {type, values} = typed(values)
        {to_string(name), type, values}
      end)

    rows =
      case specs do
        [] -> 0
        [{_, _, values} | _] -> length(values)
      end

    if Enum.all?(specs, fn {_, _, values} -> length(values) == rows end) do
      wrap(Native.from_columns(rows, specs))
    else
      {:error, "the columns must have as many values"}
    end
  end

  defp typed({:date, values}) when is_list(values), do: {:date, Enum.map(values, &to_days/1)}
  defp typed({:datetime, values}) when is_list(values), do: {:datetime, Enum.map(values, &to_micros/1)}
  defp typed({type, values}) when type in [:f64, :i32, :i64, :bool, :str] and is_list(values), do: {type, values}

  defp typed(values) when is_list(values) do
    present = Enum.reject(values, &is_nil/1)

    type =
      cond do
        present == [] -> :str
        Enum.all?(present, &is_boolean/1) -> :bool
        Enum.all?(present, &is_integer/1) -> :i64
        Enum.all?(present, &(is_number(&1) or &1 in [:nan, :infinity, :neg_infinity])) -> :f64
        Enum.all?(present, &is_struct(&1, Date)) -> :date
        Enum.all?(present, &(is_struct(&1, NaiveDateTime) or is_struct(&1, DateTime))) -> :datetime
        true -> :str
      end

    typed({type, values})
  end

  # dates cross as days since 1970-01-01, date-times as microseconds since 1970-01-01T00:00 (of no time zone)
  @epoch_days 719_528
  @epoch ~N[1970-01-01 00:00:00.000000]

  defp to_days(%Date{} = d), do: Date.to_gregorian_days(d) - @epoch_days
  defp to_days(other), do: other

  defp to_micros(%NaiveDateTime{} = t), do: NaiveDateTime.diff(t, @epoch, :microsecond)
  defp to_micros(%DateTime{} = t), do: t |> DateTime.shift_zone!("Etc/UTC") |> DateTime.to_naive() |> to_micros()
  defp to_micros(other), do: other

  defp from_native({:date, days}), do: Enum.map(days, &(&1 && Date.from_gregorian_days(&1 + @epoch_days)))
  defp from_native({:datetime, micros}), do: Enum.map(micros, &(&1 && NaiveDateTime.add(@epoch, &1, :microsecond)))
  defp from_native({:instant, micros}), do: Enum.map(micros, &(&1 && DateTime.from_unix!(&1, :microsecond)))
  defp from_native(values), do: values

  @doc false
  def column_values(ref, name) do
    case Native.column(ref, name) do
      {:ok, values} -> {:ok, from_native(values)}
      error -> error
    end
  end

  # ---- shape and values ---------------------------------------------------------------------------------------------

  @doc "The number of rows."
  @spec height(input) :: non_neg_integer
  def height(df), do: unwrap!(Native.height(ref!(df)))

  @doc "The number of columns."
  @spec width(input) :: non_neg_integer
  def width(df), do: unwrap!(Native.width(ref!(df)))

  @doc "The shape: `{rows, columns}`."
  @spec shape(input) :: {non_neg_integer, non_neg_integer}
  def shape(df), do: {height(df), width(df)}

  @doc "The names of the columns, in order."
  @spec names(input) :: [String.t()]
  def names(df), do: unwrap!(Native.columns(ref!(df), false))

  @doc "The types of the columns, by name: `\"f64\"`, `\"i32\"`, `\"i64\"`, `\"bool\"`, `\"str\"`, `\"date\"`…"
  @spec dtypes(input) :: %{String.t() => String.t()}
  def dtypes(df) do
    r = ref!(df)
    Enum.zip(unwrap!(Native.columns(r, false)), unwrap!(Native.columns(r, true))) |> Map.new()
  end

  @doc """
  The values of a column as a list, after its type: floats (`:nan`, `:infinity`, `:neg_infinity` where so),
  integers, booleans, binaries, `Date`s (a `date` column), `NaiveDateTime`s (`datetime`, to the microsecond) or
  `DateTime`s in UTC (`instant`), `nil` where missing.
  """
  @spec column(input, String.t() | atom) :: {:ok, list} | {:error, String.t()}
  def column(df, name), do: with_ref(df, &column_values(&1, to_string(name)))

  @doc "The columns as a map of their names to lists of their values (see `column/2`)."
  @spec to_columns(input) :: {:ok, %{String.t() => list}} | {:error, String.t()}
  def to_columns(df) do
    with_ref(df, fn r ->
      Enum.reduce_while(unwrap!(Native.columns(r, false)), {:ok, %{}}, fn name, {:ok, acc} ->
        case column_values(r, name) do
          {:ok, values} -> {:cont, {:ok, Map.put(acc, name, values)}}
          error -> {:halt, error}
        end
      end)
    end)
  end

  # ---- rows ---------------------------------------------------------------------------------------------------------

  @doc "The first `n` rows."
  @spec head(input, non_neg_integer) :: result
  def head(df, n \\ 5), do: frame(df, &Native.head(&1, n))

  @doc "The last `n` rows."
  @spec tail(input, non_neg_integer) :: result
  def tail(df, n \\ 5), do: frame(df, &Native.tail(&1, n))

  @doc "The rows from `offset`, at most `length` of them."
  @spec slice(input, non_neg_integer, non_neg_integer) :: result
  def slice(df, offset, length), do: frame(df, &Native.slice(&1, offset, length))

  @doc "The rows for which the expression is true: `\"price > 100 AND city = 'Zurich'\"`."
  @spec filter(input, String.t()) :: result
  def filter(df, expression), do: frame(df, &Native.filter(&1, expression))

  @doc """
  The rows sorted by the columns (stable). Option `descending:` `true` for all columns, or a list of booleans, one
  per column.
  """
  @spec sort(input, names, keyword) :: result
  def sort(df, columns, opts \\ []) do
    columns = strings(columns)

    descending =
      case Keyword.get(opts, :descending, false) do
        flags when is_list(flags) -> flags
        flag -> List.duplicate(flag == true, length(columns))
      end

    frame(df, &Native.sort(&1, columns, descending))
  end

  @doc "The rows with distinct values of the columns (of all columns if none), the first of each."
  @spec unique(input, names) :: result
  def unique(df, columns \\ []), do: frame(df, &Native.unique(&1, strings(columns)))

  @doc "The rows with no null in the columns (in any column if none)."
  @spec drop_nulls(input, names) :: result
  def drop_nulls(df, columns \\ []), do: frame(df, &Native.drop_nulls(&1, strings(columns)))

  @doc """
  The nulls of the column replaced by the value: an integer, a float (or `:nan`, `:infinity`), a boolean or a string.
  The value is converted to the type of the column: `2.0` fills a column of integers with `2`, `2.5` is an error.
  """
  @spec fill_null(input, String.t() | atom, number | boolean | atom | String.t()) :: result
  def fill_null(df, column, value), do: frame(df, &Native.fill_null(&1, to_string(column), value))

  # ---- columns ------------------------------------------------------------------------------------------------------

  @doc "The columns named, in that order."
  @spec select(input, names) :: result
  def select(df, columns), do: frame(df, &Native.select(&1, strings(columns)))

  @doc "All the columns but those named."
  @spec drop(input, names) :: result
  def drop(df, columns), do: frame(df, &Native.drop(&1, strings(columns)))

  @doc "The column `from` renamed `to`."
  @spec rename(input, String.t() | atom, String.t() | atom) :: result
  def rename(df, from, to), do: frame(df, &Native.rename(&1, to_string(from), to_string(to)))

  @doc "The columns renamed, by a keyword list, a map or a list of `{from, to}`."
  @spec rename(input, Enumerable.t()) :: result
  def rename(df, pairs), do: Enum.reduce(pairs, df, fn {from, to}, acc -> rename(acc, from, to) end)

  @doc "The frame with a column computed by the expression (`\"units * price\"`), replacing one of that name."
  @spec with_column(input, String.t() | atom, String.t()) :: result
  def with_column(df, name, expression), do: frame(df, &Native.with_column(&1, to_string(name), expression))

  # ---- groups, joins, reshaping, statistics --------------------------------------------------------------------------

  @doc """
  A row per distinct value of the keys, with the aggregations: each `"function(column)"` or
  `"function(column) as name"`, the function one of `sum`, `mean`, `min`, `max`, `median`, `std`, `var`, `first`,
  `count` (`"count()"`), `n_unique` and `"quantile(column, 0.9)"`.
  """
  @spec group_by(input, names, String.t() | [String.t()]) :: result
  def group_by(df, keys, aggregations), do: frame(df, &Native.group_by(&1, strings(keys), List.wrap(aggregations)))

  @doc """
  The rows joined with those of `other` whose values of the columns `on` are equal. Options: `how:` `:inner`
  (default), `:left`, `:right`, `:full`, `:semi` or `:anti`; `right_on:` the columns of `other` when their names
  differ; `suffix:` for a column of `other` with the name of one of this frame (default `"_right"`).
  """
  @spec join(input, input, names, keyword) :: result
  def join(df, other, on, opts \\ []) do
    how = opts |> Keyword.get(:how, :inner) |> to_string()
    suffix = Keyword.get(opts, :suffix, "_right")
    right_on = if r = opts[:right_on], do: strings(r)

    with_ref(other, fn o -> frame(df, &Native.join(&1, o, strings(on), right_on, how, suffix)) end)
  end

  @doc "The rows of the frames one after the other (the columns of all of them, null where a frame lacks one)."
  @spec concat([input]) :: result
  def concat(frames) when is_list(frames) and frames != [] do
    Enum.reduce_while(frames, {:ok, []}, fn df, {:ok, acc} ->
      case df do
        {:error, _} = e -> {:halt, e}
        _ -> {:cont, {:ok, [ref!(df) | acc]}}
      end
    end)
    |> case do
      {:ok, refs} -> wrap(Native.concat(Enum.reverse(refs)))
      error -> error
    end
  end

  @doc """
  A row per distinct value of the `index` columns and a column per distinct value of the column `columns`, the values
  of the column `values` aggregated. Option `aggregate:` `"sum"` (default), `"mean"`, `"min"`, `"max"`, `"first"` or
  `"count"`.
  """
  @spec pivot(input, names, String.t() | atom, String.t() | atom, keyword) :: result
  def pivot(df, index, columns, values, opts \\ []) do
    aggregate = opts |> Keyword.get(:aggregate, "sum") |> to_string()
    frame(df, &Native.pivot(&1, strings(index), to_string(columns), to_string(values), aggregate))
  end

  @doc """
  The value columns gathered into two columns, a row per row and column. Options: `values:` the columns gathered (all
  those not in `ids` by default), `variable_name:` (`"variable"`) and `value_name:` (`"value"`).
  """
  @spec melt(input, names, keyword) :: result
  def melt(df, ids, opts \\ []) do
    values = strings(Keyword.get(opts, :values, []))
    variable = opts |> Keyword.get(:variable_name, "variable") |> to_string()
    value = opts |> Keyword.get(:value_name, "value") |> to_string()
    frame(df, &Native.melt(&1, strings(ids), values, variable, value))
  end

  @doc "Each distinct value of the column with its number of rows (column `count`), the most frequent first."
  @spec value_counts(input, String.t() | atom) :: result
  def value_counts(df, column), do: frame(df, &Native.value_counts(&1, to_string(column)))

  @doc "A row per column: its type, count, nulls, mean, standard deviation, minimum, quartiles and maximum."
  @spec describe(input) :: result
  def describe(df), do: frame(df, &Native.describe/1)

  @doc "A copy held in columns: the view computed once, independent of its source."
  @spec collect(input) :: result
  def collect(df), do: frame(df, &Native.collect/1)

  # ---- SQL ----------------------------------------------------------------------------------------------------------

  @doc """
  The result of a SQL query over the frame, the table `self`:

      Molap.sql(sales, "SELECT city, SUM(units) AS units FROM self GROUP BY city ORDER BY units DESC")

  SELECT (DISTINCT), WHERE, GROUP BY, HAVING, ORDER BY, LIMIT/OFFSET, joins, subqueries, WITH, UNION/EXCEPT/INTERSECT
  and aggregates; an invalid or unsupported query gives `{:error, message}`, the message saying where. To query
  several frames, register them in a `Molap.SQLContext`.
  """
  @spec sql(input, String.t()) :: result
  def sql(df, query), do: frame(df, &Native.sql(&1, query))

  # ---- output -------------------------------------------------------------------------------------------------------

  @doc "The frame as a table of text, at most `max_rows` rows."
  @spec to_text(input, pos_integer) :: {:ok, String.t()} | {:error, String.t()}
  def to_text(df, max_rows \\ 10), do: with_ref(df, &Native.to_text(&1, max_rows))

  @doc "The frame as CSV text."
  @spec to_csv(input) :: {:ok, String.t()} | {:error, String.t()}
  def to_csv(df), do: with_ref(df, &Native.to_csv/1)

  @doc "The frame as a JSON array of objects."
  @spec to_json(input) :: {:ok, String.t()} | {:error, String.t()}
  def to_json(df), do: with_ref(df, &Native.to_json/1)

  @doc "The frame as the bytes of a Parquet file."
  @spec dump_parquet(input) :: {:ok, binary} | {:error, String.t()}
  def dump_parquet(df), do: with_ref(df, &Native.to_parquet/1)

  @doc "Writes the frame as a CSV file."
  @spec write_csv(input, Path.t()) :: :ok | {:error, String.t()}
  def write_csv(df, path), do: with_ref(df, &Native.write_csv(&1, path))

  @doc "Writes the frame as a Parquet file."
  @spec write_parquet(input, Path.t()) :: :ok | {:error, String.t()}
  def write_parquet(df, path), do: with_ref(df, &Native.write_parquet(&1, path))

  # ---- bang variants ------------------------------------------------------------------------------------------------

  @bangs [
    read_csv: 1, read_csv: 2, load_csv: 1, load_csv: 2, load_json: 1, read_parquet: 1, load_parquet: 1, new: 1,
    column: 2, to_columns: 1, head: 1, head: 2, tail: 1, tail: 2, slice: 3, filter: 2, sort: 2, sort: 3,
    unique: 1, unique: 2, drop_nulls: 1, drop_nulls: 2, fill_null: 3, select: 2, drop: 2, rename: 2, rename: 3,
    with_column: 3, group_by: 3, join: 3, join: 4, concat: 1, pivot: 4, pivot: 5, melt: 2, melt: 3,
    value_counts: 2, describe: 1, collect: 1, to_text: 1, to_text: 2, to_csv: 1, to_json: 1, dump_parquet: 1,
    write_csv: 2, write_parquet: 2, sql: 2
  ]

  for {name, arity} <- @bangs do
    args = Macro.generate_arguments(arity, __MODULE__)
    @doc "As `#{name}/#{arity}`, the value returned and `Molap.Error` raised on an error."
    def unquote(:"#{name}!")(unquote_splicing(args)), do: unwrap!(unquote(name)(unquote_splicing(args)))
  end

  # ---- helpers ------------------------------------------------------------------------------------------------------

  defp delimiter(opts) do
    case Keyword.get(opts, :delimiter, ",") do
      <<c>> -> c
      c when is_integer(c) -> c
      other -> raise ArgumentError, "a delimiter is one byte, got: #{inspect(other)}"
    end
  end

  defp strings(names) when is_list(names), do: Enum.map(names, &to_string/1)
  defp strings(name), do: [to_string(name)]

  @doc false
  def wrap({:ok, ref}) when is_reference(ref), do: {:ok, %DataFrame{ref: ref}}
  def wrap(other), do: other

  defp with_ref(%DataFrame{ref: ref}, f), do: f.(ref)
  defp with_ref({:ok, %DataFrame{ref: ref}}, f), do: f.(ref)
  defp with_ref({:error, _} = error, _f), do: error
  defp with_ref(other, _f), do: raise(ArgumentError, "not a Molap.DataFrame: #{inspect(other)}")

  defp frame(df, f), do: with_ref(df, fn ref -> wrap(f.(ref)) end)

  @doc false
  def ref!(%DataFrame{ref: ref}), do: ref
  def ref!({:ok, %DataFrame{ref: ref}}), do: ref
  def ref!({:error, message}), do: raise(Molap.Error, message: message)
  def ref!(other), do: raise(ArgumentError, "not a Molap.DataFrame: #{inspect(other)}")

  defp unwrap!(:ok), do: :ok
  defp unwrap!({:ok, value}), do: value
  defp unwrap!({:error, message}), do: raise(Molap.Error, message: message)
end
