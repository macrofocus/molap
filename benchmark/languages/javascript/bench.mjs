// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// MOLAP in JavaScript (the npm package molap, built from MOLAP's Kotlin sources) against Arquero, Danfo.js and
// nodejs-polars: the common benchmark of benchmark/languages/README.md (the same data and twelve operations as in
// every language, each result materialised and checked against MOLAP's, 2 warm-up runs then the median of 5). This is one
// start of Node.js; npm run bench makes five (starts.mjs) and keeps the median of each time.
//
//   ./gradlew :molap-api:jsNodeProductionLibraryDistribution          # the package, in api/build/dist/js
//   cd benchmark/languages/javascript && npm install
//   npm run bench                                   # all: arquero danfo polars
//   npm run bench -- arquero polars                 # some
//
// Writes benchmark/results/languages/javascript-<library>.json. DATASET overrides the path of dataset.csv.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { createRequire } from 'node:module';
import * as molap from 'molap';

const require = createRequire(import.meta.url);
const here = import.meta.dirname;
const repo = path.resolve(here, '../../..');
const datasetPath = process.env.DATASET ?? path.join(repo, 'build/dataframe-benchmark/dataset.csv');
// one start of several (starts.mjs) writes its results apart
const outDir = process.env.MOLAP_BENCHMARK_OUT ?? path.join(repo, 'benchmark/results/languages');
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'molap-bench-'));
const WARMUP = 2;
const RUNS = 5;

if (!fs.existsSync(datasetPath)) {
    console.error(`${datasetPath} is missing: run python3 benchmark/languages/make_dataset.py`);
    process.exit(1);
}

const OPERATIONS = [
    'Read CSV', 'Filter', 'Computed column', 'Sort by value', 'Sort by category', 'Group by, sum',
    'Group by, 3 aggregates', 'Join', 'Filter, group by', 'Unique', 'Value counts', 'Write CSV',
];

/** The categories of the join: cat-<i>, region-<i % 10>, i / 1000. */
const categoryColumns = {
    category: Array.from({ length: 1000 }, (_, i) => `cat-${i}`),
    region: Array.from({ length: 1000 }, (_, i) => `region-${i % 10}`),
    weight: Float64Array.from({ length: 1000 }, (_, i) => i / 1000),
};

const sum = (values) => { let s = 0; for (const v of values) s += Number(v); return s; };
const lines = (file) => { const t = fs.readFileSync(file, 'utf8'); let n = 0; for (let i = 0; i < t.length; i++) if (t.charCodeAt(i) === 10) n++; return n; };

// ---- the libraries: each operation returns its materialised result, `check` a summary compared with MOLAP's ---------

const libraries = {
    molap: () => {
        const cats = molap.fromColumns(categoryColumns);
        const csv = path.join(tmp, 'molap.csv');
        return {
            name: 'MOLAP',
            version: JSON.parse(fs.readFileSync(require.resolve('molap/package.json'), 'utf8')).version,
            read: () => molap.readCsv(fs.readFileSync(datasetPath, 'utf8')),
            ops: {
                'Filter': (df) => df.filter('value > 0.5').collect(),
                'Computed column': (df) => df.withColumn('amount', 'value * qty').collect(),
                'Sort by value': (df) => df.sort(['value']).collect(),
                'Sort by category': (df) => df.sort(['category']).collect(),
                'Group by, sum': (df) => df.groupBy(['category']).agg(['sum(value) as value']).collect(),
                'Group by, 3 aggregates': (df) => df.groupBy(['category']).agg(['sum(value) as value_sum', 'mean(qty) as qty_mean', 'count() as n']).collect(),
                'Join': (df) => df.join(cats, ['category']).collect(),
                'Filter, group by': (df) => df.filter('value > 0.5').groupBy(['category']).agg(['sum(qty) as qty']).collect(),
                'Unique': (df) => df.select(['category']).unique().collect(),
                'Value counts': (df) => df.valueCounts('category').collect(),
                'Write CSV': (df) => { fs.writeFileSync(csv, df.toCsv()); return csv; },
            },
            rows: (r) => r.height,
            column: (r, c) => r.getColumn(c),
        };
    },

    arquero: () => {
        const aq = require('arquero');
        const { op } = aq;
        const cats = aq.table({ ...categoryColumns, weight: Array.from(categoryColumns.weight) });
        const csv = path.join(tmp, 'arquero.csv');
        return {
            name: 'Arquero',
            version: require('arquero/package.json').version,
            read: () => aq.fromCSV(fs.readFileSync(datasetPath, 'utf8')),
            ops: {
                'Filter': (dt) => dt.filter((d) => d.value > 0.5).reify(),
                'Computed column': (dt) => dt.derive({ amount: (d) => d.value * d.qty }),
                'Sort by value': (dt) => dt.orderby('value').reify(),
                'Sort by category': (dt) => dt.orderby('category').reify(),
                'Group by, sum': (dt) => dt.groupby('category').rollup({ value: op.sum('value') }),
                'Group by, 3 aggregates': (dt) => dt.groupby('category').rollup({ value_sum: op.sum('value'), qty_mean: op.mean('qty'), n: op.count() }),
                'Join': (dt) => dt.join(cats, 'category'),
                'Filter, group by': (dt) => dt.filter((d) => d.value > 0.5).groupby('category').rollup({ qty: op.sum('qty') }),
                'Unique': (dt) => dt.select('category').dedupe(),
                'Value counts': (dt) => dt.groupby('category').count(),
                'Write CSV': (dt) => { fs.writeFileSync(csv, dt.toCSV()); return csv; },
            },
            rows: (r) => r.numRows(),
            column: (r, c) => r.array(c),
        };
    },

    danfo: () => {
        const dfd = require('danfojs-node');
        const cats = new dfd.DataFrame({ ...categoryColumns, weight: Array.from(categoryColumns.weight) });
        const csv = path.join(tmp, 'danfo.csv');
        return {
            name: 'Danfo.js',
            version: require('danfojs-node/package.json').version,
            read: () => dfd.readCSV(datasetPath),
            ops: {
                'Filter': (df) => df.query(df['value'].gt(0.5)),
                'Computed column': (df) => df.addColumn('amount', df['value'].mul(df['qty']), { inplace: false }),
                'Sort by value': (df) => df.sortValues('value'),
                'Sort by category': (df) => df.sortValues('category'),
                'Group by, sum': (df) => df.groupby(['category']).col(['value']).sum(),
                'Group by, 3 aggregates': (df) => df.groupby(['category']).agg({ value: 'sum', qty: 'mean', id: 'count' }),
                'Join': (df) => dfd.merge({ left: df, right: cats, on: ['category'], how: 'inner' }),
                'Filter, group by': (df) => { const f = df.query(df['value'].gt(0.5)); return f.groupby(['category']).col(['qty']).sum(); },
                'Unique': (df) => df['category'].unique(),
                'Value counts': (df) => df['category'].valueCounts(),
                'Write CSV': (df) => { dfd.toCSV(df, { filePath: csv }); return csv; },
            },
            rows: (r) => r.shape[0],
            column: (r, c) => r[c].values,
            // the aggregated columns are named after their function: as the others name them (outside the timing)
            normalize: (name, r) => {
                const names = { 'Group by, sum': { value_sum: 'value' }, 'Group by, 3 aggregates': { id_count: 'n' }, 'Filter, group by': { qty_sum: 'qty' } }[name];
                return names ? r.rename(names) : r;
            },
        };
    },

    polars: () => {
        const pl = require('nodejs-polars');
        const cats = pl.DataFrame({ ...categoryColumns, weight: Array.from(categoryColumns.weight) });
        const csv = path.join(tmp, 'polars.csv');
        return {
            name: 'nodejs-polars',
            version: require('nodejs-polars/package.json').version,
            read: () => pl.readCSV(datasetPath),
            ops: {
                'Filter': (df) => df.filter(pl.col('value').gt(0.5)),
                'Computed column': (df) => df.withColumns(pl.col('value').mul(pl.col('qty')).alias('amount')),
                'Sort by value': (df) => df.sort({ by: 'value', maintainOrder: true }),
                'Sort by category': (df) => df.sort({ by: 'category', maintainOrder: true }),
                'Group by, sum': (df) => df.groupBy('category').agg(pl.col('value').sum()),
                'Group by, 3 aggregates': (df) => df.groupBy('category').agg(pl.col('value').sum().alias('value_sum'), pl.col('qty').mean().alias('qty_mean'), pl.len().alias('n')),
                'Join': (df) => df.join(cats, { on: 'category' }),
                'Filter, group by': (df) => df.filter(pl.col('value').gt(0.5)).groupBy('category').agg(pl.col('qty').sum()),
                'Unique': (df) => df.select('category').unique(),
                'Value counts': (df) => df.getColumn('category').valueCounts(),
                'Write CSV': (df) => { df.writeCSV(csv); return csv; },
            },
            rows: (r) => r.height,
            column: (r, c) => r.getColumn(c).toArray(),
        };
    },
};

// ---- what each result must equal ------------------------------------------------------------------------------------

/** A summary of the result of an operation, the same for every library if they did the same work. */
function summary(lib, name, r) {
    const rows = () => lib.rows(r);
    const total = (c) => sum(lib.column(r, c));
    switch (name) {
        case 'Read CSV': return { rows: rows(), value: total('value') };
        case 'Filter': return { rows: rows(), value: total('value') };
        case 'Computed column': return { rows: rows(), amount: total('amount') };
        case 'Sort by value': { const ids = lib.column(r, 'id'); return { rows: rows(), first: ids[0], last: ids[ids.length - 1] }; }
        case 'Sort by category': { const ids = lib.column(r, 'id'); const c = lib.column(r, 'category'); return { rows: rows(), ids: [0, 1, 2, 499_999, ids.length - 1].map((i) => ids[i]), first: c[0], last: c[c.length - 1] }; }
        case 'Group by, sum': return { rows: rows(), value: total('value') };
        case 'Group by, 3 aggregates': return { rows: rows(), value: total('value_sum'), qty: total('qty_mean'), n: total('n') };
        case 'Join': return { rows: rows(), weight: total('weight') };
        case 'Filter, group by': return { rows: rows(), qty: total('qty') };
        // Danfo.js gives series here
        case 'Unique': return { rows: Array.isArray(r.values) ? r.values.length : rows() };
        case 'Value counts': return Array.isArray(r.values) ? { rows: r.values.length, count: sum(r.values) } : { rows: rows(), count: total('count') };
        case 'Write CSV': return { lines: lines(r) };
    }
}

function same(a, b) {
    for (const k of Object.keys(a)) {
        const x = a[k], y = b[k];
        if (typeof x === 'number' && typeof y === 'number') {
            if (Math.abs(x - y) > 1e-6 * Math.max(1, Math.abs(x))) return false;
        } else if (JSON.stringify(x) !== JSON.stringify(y)) return false;
    }
    return true;
}

// ---- timing ---------------------------------------------------------------------------------------------------------

const median = (xs) => { const s = [...xs].sort((a, b) => a - b); return s[Math.floor(s.length / 2)]; };

/** An operation whose first run takes longer than this is timed by that run alone (Danfo.js's sorts take minutes). */
const SLOW_MS = 10_000;
const timedOnce = new Set();

async function time(fn, label) {
    let result;
    for (let i = 0; i < WARMUP; i++) {
        const t = performance.now();
        result = await fn();
        const ms = performance.now() - t;
        globalThis.gc?.();
        if (i === 0 && ms > SLOW_MS) { timedOnce.add(label); return { ms, result }; }
    }
    const times = [];
    for (let i = 0; i < RUNS; i++) {
        const t = performance.now();
        result = await fn();
        times.push(performance.now() - t);
        globalThis.gc?.();
    }
    return { ms: median(times), result };
}

async function run(key) {
    const lib = libraries[key]();
    console.log(`\n${lib.name} ${lib.version}`);
    const results = {};
    const read = await time(lib.read, `${lib.name}: Read CSV`);
    const df = read.result;
    results['Read CSV'] = { ms: read.ms, summary: summary(lib, 'Read CSV', df) };
    console.log(`  ${'Read CSV'.padEnd(24)} ${read.ms.toFixed(2).padStart(10)} ms`);
    for (const [name, fn] of Object.entries(lib.ops)) {
        try {
            const { ms, result } = await time(() => fn(df), `${lib.name}: ${name}`);
            results[name] = { ms, summary: summary(lib, name, lib.normalize ? lib.normalize(name, result) : result) };
            console.log(`  ${name.padEnd(24)} ${ms.toFixed(2).padStart(10)} ms`);
        } catch (e) {
            results[name] = { error: e.message };
            console.log(`  ${name.padEnd(24)} failed: ${e.message}`);
        }
    }
    return { lib, results };
}

const notes = {
    arquero: 'Arquero on its defaults (JavaScript, one thread): filter() then reify() to materialise, derive() for the computed column, orderby() then reify() for the sorts (stable), groupby().rollup(), join(), dedupe(), groupby().count(), toCSV().',
    danfo: 'Danfo.js (danfojs-node) on its defaults: readCSV(path), query(), addColumn(), sortValues(), groupby().col().sum() and groupby().agg(), merge(), unique(), valueCounts(), toCSV({filePath}); the aggregated columns renamed outside the timing.',
    polars: 'nodejs-polars (Polars in Rust through N-API) on its defaults, on all cores: readCSV(path), filter(), withColumns(), sort({maintainOrder: true}) for stable sorts, groupBy().agg(), join(), unique(), valueCounts(), writeCSV(path).',
};

const machine = `${process.env.MOLAP_BENCHMARK_MACHINE ?? `${os.cpus()[0].model}, ${os.cpus().length} cores, macOS ${execFileSync('sw_vers', ['-productVersion']).toString().trim().split('.')[0]}`}, Node.js ${process.versions.node}`;
const chosen = process.argv.slice(2).length ? process.argv.slice(2) : ['arquero', 'danfo', 'polars'];
const reference = await run('molap');
for (const key of chosen) {
    const { lib, results } = await run(key);
    const operations = [];
    const problems = [];
    for (const name of OPERATIONS) {
        const m = reference.results[name], o = results[name];
        if (!o || o.error) { problems.push(`${name}: ${o?.error ?? 'not run'}`); continue; }
        if (!same(m.summary, o.summary)) {
            problems.push(`${name}: ${JSON.stringify(o.summary)} instead of ${JSON.stringify(m.summary)}`);
            continue;
        }
        operations.push({ name, molap_ms: +m.ms.toPrecision(4), other_ms: +o.ms.toPrecision(4) });
    }
    const once = [...timedOnce].filter((l) => l.startsWith(`${lib.name}: `)).map((l) => l.slice(lib.name.length + 2));
    if (problems.length) console.log(`  not the same as MOLAP's, left out:\n    ${problems.join('\n    ')}`);
    const json = {
        language: 'JavaScript',
        library: `${lib.name} ${lib.version}`,
        machine,
        date: new Date().toISOString().slice(0, 10),
        rows: reference.results['Read CSV'].summary.rows,
        title: `JavaScript: MOLAP vs ${lib.name}`,
        source: `benchmark/languages/javascript (npm run bench -- ${key})`,
        notes: `${notes[key]} MOLAP ${reference.lib.version} is the npm package molap (Kotlin/JS, one thread), called as any JavaScript library; its filters, sorts, computed columns, joins and aggregations are views (an aggregation is computed when first read), each copied with collect() inside the timing. Every result was checked against MOLAP's (row counts, sums, the ids at fixed positions of the sorts). Read CSV includes reading the file as text; Write CSV writes the file. Node.js ${process.versions.node} with --max-old-space-size=8192 --expose-gc (a collection between runs, outside the timing); ${WARMUP} warm-up runs, then the median of ${RUNS}.${once.length ? ` Timed by one run, as the first took over ${SLOW_MS / 1000} s: ${once.join(', ')}.` : ''}${problems.length ? ` Left out, not the same as MOLAP's: ${problems.join('; ')}.` : ''}`,
        operations,
    };
    fs.writeFileSync(path.join(outDir, `javascript-${key}.json`), JSON.stringify(json, null, 2) + '\n');
    console.log(`  written: javascript-${key}.json${problems.length ? ` (${problems.length} left out)` : ''}`);
}
fs.rmSync(tmp, { recursive: true, force: true });
