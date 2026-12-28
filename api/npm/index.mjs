// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The API of MOLAP for JavaScript: its data frames, readers and constructors (molap.mjs also holds the classes the
// libraries under MOLAP export, which are not part of this package's API).
export { DataFrame, GroupBy, SqlContext, readCsv, readJson, readParquet, fromColumns, fromRecords } from './molap.mjs';
