# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule Molap.MixProject do
  use Mix.Project

  @version "2027.1.0"

  def project do
    [
      app: :molap,
      version: @version,
      elixir: "~> 1.15",
      start_permanent: Mix.env() == :prod,
      compilers: [:elixir_make] ++ Mix.compilers(),
      make_targets: ["all"],
      make_clean: ["clean"],
      deps: deps(),
      description: "MOLAP for Elixir: the data frames of MOLAP as a NIF over its C library (libmolap).",
      package: package(),
      docs: [main: "Molap"]
    ]
  end

  def application, do: [extra_applications: []]

  # The package of Hex: the NIF is compiled at installation, against the libmolap of MOLAP_LIB or the archive of the
  # platform pinned in libmolap.sha256 (downloaded by scripts/libmolap.sh, linked statically)
  defp package do
    [
      licenses: ["Apache-2.0"],
      links: %{"Website" => "https://www.molap.org", "Documentation" => "https://www.molap.org/documentation/"},
      files: ~w(lib c_src scripts Makefile libmolap.sha256 mix.exs README.md LICENSE
                NOTICE THIRD-PARTY-NOTICES.txt THIRD-PARTY-NOTICES-LIBRARIES.txt)
    ]
  end

  defp deps do
    [{:elixir_make, "~> 0.9", runtime: false}]
  end
end
