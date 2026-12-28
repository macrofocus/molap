# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

defmodule Examples.Case do
  @moduledoc "The case of the examples: run in the folder of sales.csv, the sales of the Kotlin examples."
  use ExUnit.CaseTemplate

  @resources Path.expand("../../kotlin/src/test/resources", __DIR__)

  setup_all do
    File.cd!(@resources)
    :ok
  end
end

ExUnit.start()
