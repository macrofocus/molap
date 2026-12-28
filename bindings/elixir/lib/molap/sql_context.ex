# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule Molap.SQLContext do
  @moduledoc """
  Frames registered under names, queried together in SQL:

      ctx = Molap.SQLContext.new(sales: sales, cantons: cantons)
      Molap.SQLContext.tables(ctx)       #=> ["sales", "cantons"]
      Molap.SQLContext.execute(ctx, "SELECT c.canton, SUM(s.units) FROM sales s JOIN cantons c ON s.city = c.city GROUP BY 1")

  The context is held by the C library and released when the last term referring to it is garbage collected; it
  keeps the frames registered in it alive. Unlike Elixir data, it is **mutable**: `register/3` and `unregister/2`
  change the context itself, seen through every term referring to it (`register/3` returns it, so that calls pipe).
  Several processes may query a context at once; registering waits for the queries running.
  """
  alias Molap.Native

  @enforce_keys [:ref]
  defstruct [:ref]

  @type t :: %__MODULE__{ref: reference()}
  @type input :: t | {:ok, t} | {:error, String.t()}

  @doc "A context, with the frames of a keyword list, a map or a list of `{name, frame}` registered in it."
  @spec new(Enumerable.t()) :: t
  def new(frames \\ []) do
    {:ok, ref} = Native.context_new()
    Enum.reduce(frames, %__MODULE__{ref: ref}, fn {name, df}, ctx -> register!(ctx, name, df) end)
  end

  @doc "Registers the frame under the name (replacing a frame of that name): `{:ok, context}`."
  @spec register(input, String.t() | atom, Molap.input()) :: {:ok, t} | {:error, String.t()}
  def register({:ok, ctx}, name, df), do: register(ctx, name, df)
  def register({:error, _} = error, _name, _df), do: error

  def register(%__MODULE__{ref: ref} = ctx, name, df) do
    case df do
      {:error, _} = error ->
        error

      _ ->
        case Native.context_register(ref, to_string(name), Molap.ref!(df)) do
          :ok -> {:ok, ctx}
          error -> error
        end
    end
  end

  @doc "As `register/3`, the context returned and `Molap.Error` raised on an error."
  @spec register!(input, String.t() | atom, Molap.input()) :: t
  def register!(ctx, name, df), do: unwrap!(register(ctx, name, df))

  @doc "Removes the frame registered under the name: `true` if there was one, `false` if none."
  @spec unregister(input, String.t() | atom) :: boolean
  def unregister(ctx, name), do: unwrap!(Native.context_unregister(ref!(ctx), to_string(name)))

  @doc "The names of the frames registered, in the order they were registered."
  @spec tables(input) :: [String.t()]
  def tables(ctx), do: unwrap!(Native.context_tables(ref!(ctx)))

  @doc "The result of a SQL query over the frames registered, `{:ok, frame}` or `{:error, message}`."
  @spec execute(input, String.t()) :: Molap.result()
  def execute({:error, _} = error, _query), do: error
  def execute(ctx, query), do: Molap.wrap(Native.context_execute(ref!(ctx), query))

  @doc "As `execute/2`, the frame returned and `Molap.Error` raised on an error."
  @spec execute!(input, String.t()) :: Molap.frame()
  def execute!(ctx, query), do: unwrap!(execute(ctx, query))

  defp ref!(%__MODULE__{ref: ref}), do: ref
  defp ref!({:ok, %__MODULE__{ref: ref}}), do: ref
  defp ref!({:error, message}), do: raise(Molap.Error, message: message)
  defp ref!(other), do: raise(ArgumentError, "not a Molap.SQLContext: #{inspect(other)}")

  defp unwrap!({:ok, value}), do: value
  defp unwrap!({:error, message}), do: raise(Molap.Error, message: message)
end

defimpl Inspect, for: Molap.SQLContext do
  def inspect(ctx, _opts) do
    case Molap.Native.context_tables(ctx.ref) do
      {:ok, tables} -> "#Molap.SQLContext<" <> Enum.join(tables, ", ") <> ">"
      {:error, message} -> "#Molap.SQLContext<error: #{message}>"
    end
  end
end
