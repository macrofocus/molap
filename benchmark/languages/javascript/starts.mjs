// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The benchmark of bench.mjs in several starts of Node.js, one after the other, and the median of each time over them:
// on the Mac about one start in six is 25 % slower than the others from its first operation to its last, with the same code.
//
//   npm run bench                                   # all: arquero danfo polars
//   npm run bench -- arquero polars                 # some
//   STARTS=1 npm run bench                          # one start (default 5)
//
// The times of every start are kept in build/language-benchmark/javascript-starts/<start>.
import fs from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';

const here = import.meta.dirname;
const repo = path.resolve(here, '../../..');
const starts = Number(process.env.STARTS ?? 5);
const apart = path.join(repo, 'build/language-benchmark/javascript-starts');
const outDir = path.join(repo, 'benchmark/results/languages');
const chosen = process.argv.slice(2).length ? process.argv.slice(2) : ['arquero', 'danfo', 'polars'];
const median = (xs) => { const s = [...xs].sort((a, b) => a - b); const h = s.length >> 1; return s.length % 2 ? s[h] : (s[h - 1] + s[h]) / 2; };

fs.rmSync(apart, { recursive: true, force: true });
for (let i = 1; i <= starts; i++) {
    console.log(`\n==== start ${i} of ${starts}`);
    const out = path.join(apart, String(i));
    fs.mkdirSync(out, { recursive: true });
    const { status } = spawnSync(process.execPath, ['--max-old-space-size=8192', '--expose-gc', path.join(here, 'bench.mjs'), ...chosen],
        { cwd: here, stdio: 'inherit', env: { ...process.env, MOLAP_BENCHMARK_OUT: out } });
    if (status !== 0) process.exit(status ?? 1);
}
for (const key of chosen) {
    const file = `javascript-${key}.json`;
    const all = Array.from({ length: starts }, (_, i) => JSON.parse(fs.readFileSync(path.join(apart, String(i + 1), file), 'utf8')));
    const result = all[all.length - 1];
    // an operation that one start left out (another result than MOLAP's) is left out
    result.operations = result.operations.filter((o) => all.every((a) => a.operations.some((x) => x.name === o.name))).map((o) => {
        const of = (field) => +median(all.map((a) => a.operations.find((x) => x.name === o.name)[field])).toPrecision(4);
        return { ...o, molap_ms: of('molap_ms'), other_ms: of('other_ms') };
    });
    if (starts > 1) result.notes += ` The median of ${starts} starts of Node.js.`;
    fs.writeFileSync(path.join(outDir, file), JSON.stringify(result, null, 2) + '\n');
    console.log(`written: ${file} (median of ${starts} starts)`);
}
