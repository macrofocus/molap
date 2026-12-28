# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule MolapBench.MixProject do
  use Mix.Project

  # MOLAP (the Elixir binding over libmolap) against Explorer: mix run bench.exs
  def project do
    [
      app: :molap_bench,
      version: "0.1.0",
      elixir: "~> 1.15",
      start_permanent: false,
      deps: [
        {:molap, path: "../../../bindings/elixir"},
        {:explorer, "~> 0.11"}
      ]
    ]
  end

  def application, do: [extra_applications: [:logger]]
end
