# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule Molap.Native do
  @moduledoc false
  # The NIF over libmolap (c_src/molap_nif.c). Each function returns {:ok, value} or {:error, message}.
  @on_load :load_nif

  def load_nif do
    path = :filename.join(:code.priv_dir(:molap), ~c"molap_nif")
    :erlang.load_nif(path, 0)
  end

  defp nif, do: :erlang.nif_error(:molap_nif_not_loaded)

  def version, do: nif()
  def read_csv(_text, _delimiter), do: nif()
  def read_csv_file(_path, _delimiter), do: nif()
  def read_json(_text), do: nif()
  def read_parquet(_bytes), do: nif()
  def read_parquet_file(_path), do: nif()
  def from_columns(_rows, _columns), do: nif()
  def height(_frame), do: nif()
  def width(_frame), do: nif()
  def columns(_frame, _types), do: nif()
  def column(_frame, _name), do: nif()
  def head(_frame, _n), do: nif()
  def tail(_frame, _n), do: nif()
  def slice(_frame, _offset, _length), do: nif()
  def filter(_frame, _expression), do: nif()
  def sort(_frame, _names, _descending), do: nif()
  def unique(_frame, _names), do: nif()
  def drop_nulls(_frame, _names), do: nif()
  def fill_null(_frame, _name, _value), do: nif()
  def select(_frame, _names), do: nif()
  def drop(_frame, _names), do: nif()
  def rename(_frame, _from, _to), do: nif()
  def with_column(_frame, _name, _expression), do: nif()
  def group_by(_frame, _keys, _aggregations), do: nif()
  def join(_frame, _other, _left_on, _right_on, _how, _suffix), do: nif()
  def concat(_frames), do: nif()
  def pivot(_frame, _index, _columns, _values, _aggregate), do: nif()
  def melt(_frame, _ids, _values, _variable_name, _value_name), do: nif()
  def value_counts(_frame, _name), do: nif()
  def describe(_frame), do: nif()
  def collect(_frame), do: nif()
  def to_text(_frame, _max_rows), do: nif()
  def to_csv(_frame), do: nif()
  def to_json(_frame), do: nif()
  def to_parquet(_frame), do: nif()
  def write_csv(_frame, _path), do: nif()
  def write_parquet(_frame, _path), do: nif()
  def sql(_frame, _query), do: nif()
  def context_new, do: nif()
  def context_register(_context, _name, _frame), do: nif()
  def context_unregister(_context, _name), do: nif()
  def context_tables(_context), do: nif()
  def context_execute(_context, _query), do: nif()
end
