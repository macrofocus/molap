# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule MolapExamples.MixProject do
  use Mix.Project

  # The Elixir examples of the MOLAP developer guide and website: each snippet between # tag::<name>[] and # end::<name>[], run by a test.
  def project do
    [
      app: :molap_examples,
      version: "0.1.0",
      elixir: "~> 1.15",
      deps: [{:molap, path: "../../bindings/elixir"}, {:explorer, "~> 0.11", only: :test}]
    ]
  end
end
