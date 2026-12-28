// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The data of the examples: sales.csv, the same 12 sales as the Kotlin and Java examples.
import fs from 'node:fs';
import { readCsv } from '@macrofocus/molap';

/** The text of sales.csv: date, region, city, product, units, price. */
export const salesCsv = fs.readFileSync(new URL('./data/sales.csv', import.meta.url), 'utf8');

/** The sales as a frame. */
export const sales = () => readCsv(salesCsv);
