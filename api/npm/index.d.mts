// The API of MOLAP for TypeScript. DataFrame and GroupBy are declared in molap.d.mts (generated from the Kotlin
// sources); the functions that take JavaScript values are declared here with their types.
import type { DataFrame, GroupBy, SqlContext } from './molap.mjs';
export { DataFrame, GroupBy, SqlContext } from './molap.mjs';

/** A value of a cell: a number, a string, a boolean, a date and time, or null. */
export type Value = number | string | boolean | Date | null;

/** A frame of CSV text, its first line the names of the columns; the types of the columns inferred. */
export declare function readCsv(text: string, delimiter?: string): DataFrame;

/** A frame of a JSON array of objects (nested objects as `a.b` columns). */
export declare function readJson(text: string): DataFrame;

/** A frame of the bytes of a Parquet file (a `Uint8Array`, a Node.js `Buffer`, or an `ArrayBuffer`). */
export declare function readParquet(bytes: Uint8Array | Int8Array | ArrayBuffer): Promise<DataFrame>;

/**
 * A frame of columns: an object whose keys are the names of the columns and whose values are arrays (or typed arrays)
 * of their values, all of the same length: `fromColumns({city: ["Zurich", "Bern"], price: [1.5, 1.2]})`.
 */
export declare function fromColumns<T extends { [K in keyof T]: ArrayLike<Value | undefined> }>(columns: T): DataFrame;

/** A frame of rows: an array of objects, their keys naming the columns (`[{city: "Zurich", price: 1.5}, …]`). */
export declare function fromRecords<T extends { [K in keyof T]: Value | undefined }>(records: ReadonlyArray<T>): DataFrame;
