# MOLAP for JavaScript and TypeScript

Data frames for Node.js and the browser: a column store with filters, sorts, group-bys, joins, pivots and computed
columns written in MOLAP's expression language, and CSV, JSON and Parquet in and out. The package is compiled from
MOLAP's Kotlin sources (Kotlin/JS), so it runs the same column store and operations as MOLAP on the JVM; it is one
ES module with its TypeScript declarations and no dependencies.

```js
import { readCsv } from '@macrofocus/molap';

const sales = readCsv(`city,product,units,price
Zurich,Laptop,3,1200
Geneva,Phone,10,650
Zurich,Phone,7,650`);

const byCity = sales
    .filter("units >= 3 AND product != 'Tablet'")
    .withColumn('revenue', 'units * price')
    .groupBy(['city'])
    .agg(['sum(revenue) as revenue', 'count() as sales']);

console.log(byCity.toRecords());
// [ { city: 'Zurich', revenue: 8150, sales: 2 }, { city: 'Geneva', revenue: 6500, sales: 1 } ]
```

## Frames

| Make one | |
| --- | --- |
| `readCsv(text, delimiter?)` | CSV text, the first line the names of the columns, the types inferred |
| `readJson(text)` | a JSON array of objects (nested objects as `a.b` columns) |
| `await readParquet(bytes)` | a Parquet file, as a `Uint8Array`, a Node.js `Buffer` or an `ArrayBuffer` |
| `fromColumns({ city: [...], price: Float64Array })` | arrays or typed arrays of the same length |
| `fromRecords([{ city, price }, ...])` | an array of objects |

A frame has `height`, `width`, `columns` and `dtypes` (`f64`, `i32`, `i64`, `bool`, `str`, `date`, `instant`…), and
its values come out with `get(row, column)`, `getColumn(column)`, `toFloat64Array(column)`, `toRecords()`,
`toColumns()`, `toCsv(delimiter?)`, `toJson()`, `toParquet()` (a `Uint8Array`) and `toText(maxRows?)`.

Every operation returns a new frame: `head`, `tail`, `slice`, `filter(expression)`, `sort(columns, descending?)`,
`unique(columns?)`, `dropNulls(columns?)`, `fillNull(column, value)`, `select`, `drop`, `rename`,
`withColumn(name, expression)`, `groupBy(keys).agg([...])` or `.count()`, `join(other, on, how?, suffix?)` (`inner`,
`left`, `right`, `full`, `semi`, `anti`), `joinOn(other, leftOn, rightOn, how?)`, `concat(others)`,
`pivot(index, columns, values, aggregate?)`, `melt(idColumns, valueColumns?)`, `valueCounts(column)`, `describe()`.
Filters, sorts and computed columns are views of their source, computed when read; `collect()` copies a frame into
columns of its own.

## Expressions

Filters and computed columns are written in MOLAP's expression language:

```js
sales.filter("region = 'West' AND (units > 5 OR price >= 1000)");
sales.withColumn('size', "IF units >= 5 THEN 'large' ELSE 'small'");
sales.withColumn('label', "UPPER(LEFT(city, 3)) + '-' + product");
sales.withColumn('revenue', 'units * [unit price]');   // names with spaces in brackets
```

Aggregations are text too: `sum`, `mean`, `min`, `max`, `median`, `std`, `var`, `first`, `n_unique`, `count()` and
`quantile(column, q)`, each with an optional `as name`.

## Node.js and the browser

The package is an ES module (`import`, not `require`) for Node.js 18 or later and the browsers of the last years. In
a page without a bundler, an import map does:

```html
<script type="importmap">{ "imports": { "@macrofocus/molap": "/node_modules/@macrofocus/molap/index.mjs" } }</script>
<script type="module">
  import { readCsv } from '@macrofocus/molap';
  const frame = readCsv(await (await fetch('sales.csv')).text());
</script>
```

## Documentation and licence

The developer guide, examples in JavaScript and TypeScript, and the benchmarks against Arquero, Danfo.js and
nodejs-polars: https://www.molap.org.

MOLAP is made by Macrofocus GmbH. It is open source, under the Apache License 2.0:
https://github.com/macrofocus/molap.
