// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// DuckDB-Wasm on the common benchmark of every language (benchmark/languages/README.md), against MOLAP on
// Kotlin/Wasm (../, ./gradlew :molap-benchmark-wasm:bench runs this first): the twelve operations on the million rows of
// dataset.csv, in SQL, on DuckDB compiled to WebAssembly (its synchronous build for Node.js, on the main thread, as
// MOLAP's Kotlin/Wasm). Each result is materialised as a table inside DuckDB (CREATE OR REPLACE TABLE … AS), as MOLAP
// copies its views with collect(); 2 warm-up runs, then the median of 5, a collection between runs.
//
// Writes its times and check values to DUCKDB_TIMES (lines "time\t<operation>\t<ms>" and "check\t<name>\t<value>", the
// check values computed as the Kotlin program computes them), which the Kotlin/Wasm run compares with its own.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const here = import.meta.dirname;
const dist = path.join(here, 'node_modules/@duckdb/duckdb-wasm/dist');
const duckdb = require(path.join(dist, 'duckdb-node-blocking.cjs'));
const version = JSON.parse(fs.readFileSync(path.join(dist, '..', 'package.json'), 'utf8')).version;

const dataset = process.env.DATASET ?? path.resolve(here, '../../../../build/dataframe-benchmark/dataset.csv');
const out = process.env.DUCKDB_TIMES ?? path.join(here, 'duckdb-times.tsv');
const csv = path.join(os.tmpdir(), 'duckdb-wasm.csv');
const WARMUP = 2;
const RUNS = 5;
const CATEGORIES = 1000;

const db = await duckdb.createDuckDB({
    mvp: { mainModule: path.join(dist, 'duckdb-mvp.wasm'), mainWorker: path.join(dist, 'duckdb-node-mvp.worker.cjs') },
    eh: { mainModule: path.join(dist, 'duckdb-eh.wasm'), mainWorker: path.join(dist, 'duckdb-node-eh.worker.cjs') },
}, new duckdb.VoidLogger(), duckdb.NODE_RUNTIME);
await db.instantiate();
const c = db.connect();
const one = (sql) => c.query(sql).toArray()[0].toJSON();
const threads = one("SELECT current_setting('threads') AS t").t;
console.log(`DuckDB-Wasm ${version} (DuckDB ${db.getVersion()}), ${threads} thread(s), Node.js ${process.versions.node}: ${dataset}`);

const times = new Map();
const checks = new Map();
const measure = (name, sql) => {
    const run = () => c.query(sql);
    for (let i = 0; i < WARMUP; i++) { run(); globalThis.gc?.(); }
    const t = [];
    for (let i = 0; i < RUNS; i++) {
        const start = performance.now();
        run();
        t.push(performance.now() - start);
        globalThis.gc?.();
    }
    t.sort((a, b) => a - b);
    times.set(name, t[RUNS >> 1]);
    console.log(`  ${name.padEnd(24)} ${t[RUNS >> 1].toFixed(2).padStart(10)} ms`);
};
const result = (name, select) => measure(name, `CREATE OR REPLACE TABLE r AS ${select}`);

/** The hash of the order of the ids of r, as the Kotlin program's orderHash (Long arithmetic, wrapping). */
const orderHash = () => {
    const ids = c.query('SELECT id FROM r').getChildAt(0).toArray();
    let h = 17n;
    for (const id of ids) h = BigInt.asIntN(64, h * 31n + BigInt(id));
    return h.toString();
};
/** The values of r's [column] per category, each weighted by its category's number + 1, summed (the Kotlin program's groups). */
const groups = (column) => String(one(`SELECT sum(CAST("${column}" AS DOUBLE) * (CAST(substr(category, 5) AS INTEGER) + 1)) AS s FROM r`).s);
/** Kotlin's String.hashCode. */
const hashCode = (s) => { let h = 0; for (let i = 0; i < s.length; i++) h = (Math.imul(31, h) + s.charCodeAt(i)) | 0; return h; };

measure('Read CSV', `CREATE OR REPLACE TABLE d AS SELECT * FROM read_csv('${dataset}')`);
checks.set('Read CSV: rows', String(one('SELECT count(*)::INTEGER AS n FROM d').n));
c.query(`CREATE OR REPLACE TABLE categories AS SELECT 'cat-' || i AS category, 'region-' || (i % 10) AS region, i / 1000.0 AS weight
         FROM range(${CATEGORIES}) t(i)`);

result('Filter', 'SELECT * FROM d WHERE value > 0.5');
checks.set('Filter: rows', String(one('SELECT count(*)::INTEGER AS n FROM r').n));
result('Computed column', 'SELECT *, value * qty AS amount FROM d');
checks.set('Computed column: sum', String(one('SELECT sum(amount) AS s FROM r').s));
result('Sort by value', 'SELECT * FROM d ORDER BY value');
checks.set('Sort by value: order', orderHash());
// stable as MOLAP's: the rows of a category in the order of the file (by id)
result('Sort by category', 'SELECT * FROM d ORDER BY category, id');
checks.set('Sort by category: order', orderHash());
result('Group by, sum', 'SELECT category, sum(value) AS value FROM d GROUP BY category');
checks.set('Group by, sum', groups('value'));
result('Group by, 3 aggregates', 'SELECT category, sum(value) AS value_sum, avg(qty) AS qty_mean, count(*) AS n FROM d GROUP BY category');
checks.set('Group by, 3 aggregates', ['value_sum', 'qty_mean', 'n'].map(groups).join(', '));
result('Join', 'SELECT * FROM d JOIN categories USING (category)');
{ const j = one('SELECT count(*)::INTEGER AS n, sum(weight) AS w FROM r'); checks.set('Join', `${j.n} ${j.w}`); }
result('Filter, group by', 'SELECT category, sum(qty) AS qty FROM d WHERE value > 0.5 GROUP BY category');
checks.set('Filter, group by', groups('qty'));
result('Unique', 'SELECT DISTINCT category FROM d');
{
    const values = c.query('SELECT category FROM r').getChildAt(0).toArray();
    checks.set('Unique', String(hashCode([...values].sort().join(','))));
}
result('Value counts', 'SELECT category, count(*) AS count FROM d GROUP BY category');
checks.set('Value counts', groups('count'));
measure('Write CSV', `COPY d TO '${csv}' (HEADER, DELIMITER ',')`);
{
    const text = fs.readFileSync(csv, 'utf8');
    let lines = 0;
    for (let i = 0; i < text.length; i++) if (text.charCodeAt(i) === 10) lines++;
    checks.set('Write CSV: lines', String(lines));
    checks.set('Write CSV: rows read back', String(one(`SELECT count(*)::INTEGER AS n FROM read_csv('${csv}')`).n));
}

const record = [
    `about\tlibrary\tDuckDB-Wasm ${version}`,
    `about\tduckdb\t${db.getVersion()}`,
    `about\tthreads\t${threads}`,
    ...[...times].map(([name, ms]) => `time\t${name}\t${ms}`),
    ...[...checks].map(([name, value]) => `check\t${name}\t${value}`),
].join('\n') + '\n';
fs.writeFileSync(out, record);
console.log(`DuckDB-Wasm times in ${out}`);
