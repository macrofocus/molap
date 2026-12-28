# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

"""The examples run in a folder of their own holding sales.csv, the small table of sales of the guide."""
import shutil
from pathlib import Path

import pytest

SALES = Path(__file__).resolve().parents[1] / "kotlin" / "src" / "test" / "resources" / "sales.csv"


@pytest.fixture(autouse=True)
def in_folder_with_sales(tmp_path, monkeypatch):
    shutil.copy(SALES, tmp_path / "sales.csv")
    monkeypatch.chdir(tmp_path)
