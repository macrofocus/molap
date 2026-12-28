# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule Molap.DataFrame do
  @moduledoc """
  A data frame of MOLAP: columns named by strings, rows by their position, held by the C library. The struct wraps
  a resource released when it is garbage collected. Use the functions of `Molap` on it.
  """
  @enforce_keys [:ref]
  defstruct [:ref]

  @type t :: %__MODULE__{ref: reference()}
end

defimpl Inspect, for: Molap.DataFrame do
  def inspect(df, _opts) do
    case Molap.Native.to_text(df.ref, 10) do
      {:ok, text} -> "#Molap.DataFrame<\n" <> String.trim_trailing(text) <> "\n>"
      {:error, message} -> "#Molap.DataFrame<error: #{message}>"
    end
  end
end

defmodule Molap.Error do
  @moduledoc "An error reported by MOLAP (an unknown column, an expression that does not parse, a missing file…)."
  defexception [:message]
end
