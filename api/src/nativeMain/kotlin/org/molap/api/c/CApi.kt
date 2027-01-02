/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package org.molap.api.c

import org.molap.io.ByteArraySource
import org.molap.parquet.ConvertedType
import org.molap.parquet.LogicalType
import org.molap.parquet.ParquetColumn
import org.molap.parquet.ParquetDataFrame
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.DoubleVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.plus
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import org.molap.api.Frame
import org.molap.csv.readCsv
import org.molap.csv.writeCsvPieces
import org.molap.dataframe.InternalMolapApi
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.columnSlice
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.mapInParallel
import org.molap.dataframe.toColumnStore
import platform.posix.FILE
import platform.posix.free
import platform.posix.malloc
import platform.posix.memcpy
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.CName
import kotlin.reflect.KClass

// The C library of MOLAP (molap.h): frames are handles (a StableRef of a Frame), released with molap_free; a function
// that fails returns NULL (or -1) and leaves its message to molap_last_error. Strings and bytes returned are allocated
// with malloc, released with molap_string_free / molap_bytes_free.

/**
 * The message of the last error, a C string of the library's own, freed when another error replaces it.
 *
 * @author Luc Girardin
 */
@kotlin.native.concurrent.ThreadLocal
internal object Errors {
    var last: CPointer<ByteVar>? = null
}

internal fun setError(t: Throwable) {
    Errors.last?.let { free(it) }
    Errors.last = cString(t.message ?: t::class.simpleName ?: "error")
}

internal fun cString(s: String): CPointer<ByteVar> {
    val bytes = s.encodeToByteArray()
    val p = malloc((bytes.size + 1L).convert())!!.reinterpret<ByteVar>()
    if (bytes.isNotEmpty()) bytes.usePinned { memcpy(p, it.addressOf(0), bytes.size.convert()) }
    p[bytes.size] = 0
    return p
}

/** As [cString], an error if [s] has the character NUL, at which the string would end for its reader. */
private fun wholeCString(s: String, other: String): CPointer<ByteVar> {
    require('\u0000' !in s) { "A value has the character NUL, at which the text would end: $other" }
    return cString(s)
}

internal fun frameOf(handle: COpaquePointer?): Frame = handle?.asStableRef<Frame>()?.get() ?: throw IllegalArgumentException("NULL frame")

internal fun handle(frame: Frame): COpaquePointer = StableRef.create(frame).asCPointer()

internal fun distinctColumns(names: Array<String>) {
    val seen = HashSet<String>(names.size * 2)
    for (name in names) require(seen.add(name)) { "Two columns named '$name'" }
}

internal inline fun frame(block: () -> Frame): COpaquePointer? = try {
    // the columns of some views are worked out when first asked for: two of the same name are an error here, not later
    handle(block().also { distinctColumns(it.columnNames()) })
} catch (t: Throwable) {
    setError(t)
    null
}

internal inline fun status(block: () -> Unit): Int = try {
    block()
    0
} catch (t: Throwable) {
    setError(t)
    -1
}

internal fun string(p: CPointer<ByteVar>?, what: String): String {
    requireNotNull(p) { "NULL $what" }
    lengthOf(p, what)
    return p.toKString()
}

/** The bytes of a C string, an error if they are more than an array holds: [toKString] would read their low 32 bits. */
private fun lengthOf(p: CPointer<ByteVar>, what: String): Int {
    val length = platform.posix.strlen(p).toLong()
    require(length <= Int.MAX_VALUE) { "The $what has $length bytes, more than the 2 GiB read at once" }
    return length.toInt()
}

private fun strings(p: CPointer<CPointerVar<ByteVar>>?, count: Int, what: String): Array<String> {
    if (count == 0) return emptyArray()
    requireNotNull(p) { "NULL $what" }
    return Array(count) { i -> p[i]?.toKString() ?: throw IllegalArgumentException("NULL in $what") }
}

/**
 * The text of UTF-8 [bytes]: when all are ASCII, as most CSV files are, char by char, several times faster on
 * Kotlin/Native than [decodeToString], which checks each sequence.
 */
private fun text(bytes: ByteArray): String {
    for (b in bytes) if (b < 0) return bytes.decodeToString()
    val chars = CharArray(bytes.size)
    for (i in bytes.indices) chars[i] = bytes[i].toInt().toChar()
    return chars.concatToString()
}

/**
 * The characters of UTF-8 [bytes], as [text], into an array to read a CSV from: when all are ASCII, widened in pieces
 * on the threads of the library (a large file's bytes are a fifth of the time of reading it on one).
 */
private fun chars(bytes: ByteArray): CharArray {
    val n = bytes.size
    val pieces = if (n < 1 shl 20) 1 else 16
    val step = (n + pieces - 1) / pieces
    val chars = CharArray(n)
    val ascii = (0 until pieces).toList().mapInParallel { k ->
        val to = minOf(n, (k + 1) * step)
        var all = 0
        for (i in k * step until to) {
            val b = bytes[i].toInt()
            all = all or b
            chars[i] = (b and 0xFF).toChar()
        }
        all >= 0
    }
    return if (ascii.all { it }) chars else bytes.decodeToString().toCharArray()
}

/** The text of a NUL-terminated C string, as [text]. */
private fun longText(p: CPointer<ByteVar>?, what: String): String {
    requireNotNull(p) { "NULL $what" }
    return text(p.readBytes(lengthOf(p, what)))
}

/** The error of the C library of the system for the file at [path], which could not be [done]. */
private fun failed(done: String, path: String): Nothing =
    throw kotlinx.io.IOException("Cannot $done $path: ${platform.posix.strerror(platform.posix.errno)?.toKString()}")

/** The number of bytes of the [file], left at its start; -1 if it has none (a pipe), or if they are too many for a C long. */
@OptIn(UnsafeNumber::class)
private fun sizeOf(file: CPointer<FILE>): Long {
    if (platform.posix.fseek(file, 0.convert(), platform.posix.SEEK_END) != 0) return -1
    val size = platform.posix.ftell(file).toLong()
    platform.posix.rewind(file)
    return size
}

/** Reads the next bytes of the [file] into [bytes], from [at] on; their number, 0 at the end. */
@OptIn(UnsafeNumber::class)
private fun read(file: CPointer<FILE>, bytes: ByteArray, at: Int, path: String): Int {
    if (at == bytes.size) return 0
    val read = bytes.usePinned { platform.posix.fread(it.addressOf(at), 1u, (bytes.size - at).convert(), file).toInt() }
    if (read == 0 && platform.posix.ferror(file) != 0) failed("read", path)
    return read
}

/** Gives [read] the file at [path] and its size ([sizeOf]). */
private inline fun <T> reading(path: String, read: (file: CPointer<FILE>, size: Long) -> T): T {
    val file = openFile(path, "rb") ?: failed("open", path)
    try {
        platform.posix.setvbuf(file, null, platform.posix._IONBF, 0u)
        return read(file, sizeOf(file))
    } finally {
        platform.posix.fclose(file)
    }
}

/** The bytes of the [file] at [path], read straight into one array (kotlinx-io copies them through its buffer). */
private fun readFile(file: CPointer<FILE>, size: Long, path: String): ByteArray {
    require(size <= Int.MAX_VALUE) { "$path has $size bytes, more than the 2 GiB read at once" }
    var bytes = ByteArray(maxOf(size, 0).toInt())
    var at = 0
    while (true) {
        while (at < bytes.size) {
            val read = read(file, bytes, at, path)
            if (read == 0) return bytes.copyOf(at) // a file that shrank while read
            at += read
        }
        // at its end, unless it is a file without a size (a pipe), or one that grew
        val more = ByteArray(FILE_BUFFER)
        val read = read(file, more, 0, path)
        if (read == 0) return bytes
        bytes = bytes.copyOf(maxOf(at + FILE_BUFFER.toLong(), minOf(at * 2L, Int.MAX_VALUE - 8L)).also {
            require(it < Int.MAX_VALUE) { "$path has more than the 2 GiB read at once" }
        }.toInt())
        more.copyInto(bytes, at, 0, read)
        at += read
    }
}

/**
 * Writes the file at [path] by the pieces [pieces] gives (the first bytes of an array, their number), without the copy
 * and the small writes of a Sink.
 */
@OptIn(UnsafeNumber::class)
private fun writeFile(path: String, pieces: (write: (ByteArray, Int) -> Unit) -> Unit) {
    val file = openFile(path, "wb") ?: failed("write", path)
    try {
        platform.posix.setvbuf(file, null, platform.posix._IONBF, 0u)
        pieces { bytes, size ->
            if (size > 0) bytes.usePinned { pinned ->
                val written = platform.posix.fwrite(pinned.addressOf(0), 1u, size.convert(), file).toLong()
                if (written != size.toLong()) failed("write", path)
            }
        }
    } catch (t: Throwable) {
        platform.posix.fclose(file)
        throw t
    }
    // a network drive, or a quota, may tell only now
    if (platform.posix.fclose(file) != 0) failed("write", path)
}

/**
 * The characters of the UTF-8 file at [path], as [chars] of [readFile]: where it is large and all ASCII, read in pieces on
 * the threads of the library, each through a buffer that stays in its cache, straight into the characters. Read whole
 * into an array first, one thread filled 37 MB of new memory: 21 of the 60 ms of reading a CSV on 48 threads.
 */
@OptIn(UnsafeNumber::class)
private fun charsOfFile(path: String): CharArray {
    reading(path) { file, size ->
        // opened once: a pipe gives its bytes to the first only, and those who open /dev/stdin share one position
        if (size < 1 shl 20 || size > Int.MAX_VALUE || path.startsWith("/dev/")) return chars(readFile(file, size, path))
        val n = size.toInt()
        val chars = CharArray(n)
        val read = (0 until n step FILE_PIECE).toList().mapInParallel { from -> readPiece(path, from, minOf(n - from, FILE_PIECE), chars) }
        // not ASCII, or a file that changed while read
        return if (read.all { it }) chars else chars(readFile(file, size, path))
    }
}

/** Reads [size] bytes of the file at [path] from [from] on into [chars] at the same place; false if not all are there, and ASCII. */
@OptIn(UnsafeNumber::class)
private fun readPiece(path: String, from: Int, size: Int, chars: CharArray): Boolean {
    val file = openFile(path, "rb") ?: return false
    try {
        platform.posix.setvbuf(file, null, platform.posix._IONBF, 0u)
        if (platform.posix.fseek(file, from.convert(), platform.posix.SEEK_SET) != 0) return false
        val buffer = ByteArray(minOf(size, FILE_BUFFER))
        var at = 0
        while (at < size) {
            val read = buffer.usePinned { platform.posix.fread(it.addressOf(0), 1u, minOf(size - at, buffer.size).convert(), file).toInt() }
            if (read <= 0) return false
            var all = 0
            val start = from + at
            for (i in 0 until read) {
                val b = buffer[i].toInt()
                all = all or b
                chars[start + i] = (b and 0xFF).toChar()
            }
            if (all < 0) return false
            at += read
        }
        return true
    } finally {
        platform.posix.fclose(file)
    }
}

/** The bytes of a piece of a file, read by one thread, and those it reads at a time. */
private const val FILE_PIECE = 1 shl 20
private const val FILE_BUFFER = 1 shl 17

// ---- the library ---------------------------------------------------------------------------------------------------

// VERSION: the version of the build, generated by the task generateMolapVersion of api/build.gradle.kts
/** The version of the library, a string to free with [releaseString]. */
@CName("molap_version")
fun version(): CPointer<ByteVar> = cString(VERSION)

/** The message of the last error, null if there was none. The library keeps the string: it is not to be freed. */
@CName("molap_last_error")
fun lastError(): CPointer<ByteVar>? = Errors.last

/** Frees a frame. */
@CName("molap_free")
fun release(frame: COpaquePointer?) {
    frame?.asStableRef<Frame>()?.dispose()
}

/** Another handle on the same frame (frames do not change): released on its own with molap_free. */
@CName("molap_clone")
fun clone(frame: COpaquePointer?): COpaquePointer? = frame { frameOf(frame) }

/** Frees a string that the library returned. */
@CName("molap_string_free")
fun releaseString(s: CPointer<ByteVar>?) {
    if (s != null) free(s)
}

/** Frees the bytes that the library returned. */
@CName("molap_bytes_free")
fun releaseBytes(b: CPointer<UByteVar>?) {
    if (b != null) free(b)
}

// ---- reading -------------------------------------------------------------------------------------------------------

/** The delimiter of a C char: 0 for the comma. */
private fun delimiterOf(delimiter: Byte): Char = if (delimiter.toInt() == 0) ',' else delimiter.toInt().toChar()

/** Reads the CSV [text]; null on an error ([lastError]). */
@CName("molap_read_csv")
fun readCsv(text: CPointer<ByteVar>?, delimiter: Byte): COpaquePointer? = frame { Frame.readCsv(longText(text, "text"), delimiterOf(delimiter)) }

/** Reads the CSV file at [path]; null on an error ([lastError]). */
@CName("molap_read_csv_file")
fun readCsvFile(path: CPointer<ByteVar>?, delimiter: Byte): COpaquePointer? =
    frame { Frame(ColumnStoreDataFrame.readCsv(charsOfFile(string(path, "path")), delimiterOf(delimiter))) }

/** Reads the JSON [text], an array of objects; null on an error ([lastError]). */
@CName("molap_read_json")
fun readJson(text: CPointer<ByteVar>?): COpaquePointer? = frame { Frame.readJson(longText(text, "text")) }

/** Reads the [length] [bytes] of a Parquet file; null on an error ([lastError]). */
@CName("molap_read_parquet")
fun readParquet(bytes: CPointer<UByteVar>?, length: Long): COpaquePointer? = frame {
    require(length in 0..Int.MAX_VALUE) { "$length bytes of Parquet: not from 0 to 2 GiB" }
    val array = requireNotNull(bytes) { "NULL bytes" }.readBytes(length.toInt())
    parquet(array)
}

/** Reads the Parquet file at [path]; null on an error ([lastError]). */
@CName("molap_read_parquet_file")
fun readParquetFile(path: CPointer<ByteVar>?): COpaquePointer? = frame { string(path, "path").let { p -> parquet(reading(p) { file, size -> readFile(file, size, p) }) } }

private fun parquet(bytes: ByteArray): Frame = runBlocking {
    val parquet = ParquetDataFrame.open(ByteArraySource(bytes))
    val frame = parquet.toColumnStore()
    val unsigned = parquet.file.columns.filter { !it.isList && it.isUnsignedLong() }.map { it.name }
    if (unsigned.isEmpty()) return@runBlocking Frame.of(frame)
    Frame.of(columnStoreOf(*frame.columns().map { name ->
        val column = frame.columnSlice(name)!!.column
        name to if (name in unsigned && column is LongColumn) unsignedColumn(column) else column
    }.toTypedArray()))
}

private fun ParquetColumn.isUnsignedLong(): Boolean =
    (logicalType as? LogicalType.IntType)?.let { it.bitWidth == 64 && !it.isSigned } ?: (leaf.convertedType == ConvertedType.UINT_64)

/** The [column] of unsigned integers, read as signed: doubles if some are beyond 2^63, as from a CSV, else as it is. */
private fun unsignedColumn(column: LongColumn): DataColumn<*> {
    val values = (0 until column.size).map { column[it] }
    if (values.none { it != null && it < 0 }) return column
    return dataColumnOf(Double::class, values.map { it?.toULong()?.toDouble() })
}

// ---- building ------------------------------------------------------------------------------------------------------

/** A frame being built from columns (molap_builder_*). */
private class Builder(val rows: Int) {
    val names = ArrayList<String>()
    val columns = ArrayList<Any>()

    /** Adds the [column] named [name], which is neither empty nor the name of a column already added. */
    inline fun add(name: String, column: () -> Any) {
        require(name.isNotEmpty()) { "An empty column name" }
        require(name !in names) { "Column '$name' added twice" }
        columns.add(column())
        names.add(name)
    }
}

/** A builder of a frame of [rows] rows, whose columns are then added; null on an error ([lastError]). */
@CName("molap_builder_new")
fun builderNew(rows: Int): COpaquePointer? = try {
    require(rows >= 0) { "A negative number of rows: $rows" }
    StableRef.create(Builder(rows)).asCPointer()
} catch (t: Throwable) {
    setError(t)
    null
}

private fun builderOf(b: COpaquePointer?): Builder = b?.asStableRef<Builder>()?.get() ?: throw IllegalArgumentException("NULL builder")

private fun valid(valid: CPointer<UByteVar>?, i: Int) = valid == null || valid[i].toInt() != 0

/** A column of the class [type], which it keeps when all its values are null, or when there are none. */
private inline fun column(type: KClass<*>, builder: Builder, value: (Int) -> Any?): DataColumn<*> =
    dataColumnOf(type, List(builder.rows) { value(it) })

/**
 * Adds a column of doubles, copied; the [validity] has 0 for a null, and is NULL when there is none. Returns 0, or -1
 * on an error ([lastError]).
 */
@CName("molap_builder_add_f64")
fun builderAddDoubles(b: COpaquePointer?, name: CPointer<ByteVar>?, values: CPointer<DoubleVar>?, validity: CPointer<UByteVar>?): Int = status {
    val builder = builderOf(b)
    val v = requireNotNull(values) { "NULL values" }
    builder.add(string(name, "name")) { if (validity == null) DoubleArray(builder.rows) { v[it] } else column(Double::class, builder) { if (valid(validity, it)) v[it] else null } }
}

/** Adds a column of 32-bit integers, as [builderAddDoubles]. */
@CName("molap_builder_add_i32")
fun builderAddInts(b: COpaquePointer?, name: CPointer<ByteVar>?, values: CPointer<IntVar>?, validity: CPointer<UByteVar>?): Int = status {
    val builder = builderOf(b)
    val v = requireNotNull(values) { "NULL values" }
    builder.add(string(name, "name")) { if (validity == null) IntArray(builder.rows) { v[it] } else column(Int::class, builder) { if (valid(validity, it)) v[it] else null } }
}

/** Adds a column of 64-bit integers, as [builderAddDoubles]. */
@CName("molap_builder_add_i64")
fun builderAddLongs(b: COpaquePointer?, name: CPointer<ByteVar>?, values: CPointer<LongVar>?, validity: CPointer<UByteVar>?): Int = status {
    val builder = builderOf(b)
    val v = requireNotNull(values) { "NULL values" }
    builder.add(string(name, "name")) { if (validity == null) LongArray(builder.rows) { v[it] } else column(Long::class, builder) { if (valid(validity, it)) v[it] else null } }
}

/** Adds a column of booleans, 0 for false, as [builderAddDoubles]. */
@CName("molap_builder_add_bool")
fun builderAddBooleans(b: COpaquePointer?, name: CPointer<ByteVar>?, values: CPointer<UByteVar>?, validity: CPointer<UByteVar>?): Int = status {
    val builder = builderOf(b)
    val v = requireNotNull(values) { "NULL values" }
    builder.add(string(name, "name")) { if (validity == null) BooleanArray(builder.rows) { v[it].toInt() != 0 } else column(Boolean::class, builder) { if (valid(validity, it)) v[it].toInt() != 0 else null } }
}

/** Adds a column of strings, copied, a NULL one for a null. Returns 0, or -1 on an error ([lastError]). */
@CName("molap_builder_add_str")
fun builderAddStrings(b: COpaquePointer?, name: CPointer<ByteVar>?, values: CPointer<CPointerVar<ByteVar>>?): Int = status {
    val builder = builderOf(b)
    val v = requireNotNull(values) { "NULL values" }
    builder.add(string(name, "name")) { column(String::class, builder) { i -> v[i]?.let { string(it, "value") } } }
}

/** Adds a column of dates, in days from 1970-01-01, as [builderAddDoubles]. */
@CName("molap_builder_add_date")
fun builderAddDates(b: COpaquePointer?, name: CPointer<ByteVar>?, values: CPointer<IntVar>?, validity: CPointer<UByteVar>?): Int = status {
    val builder = builderOf(b)
    val v = requireNotNull(values) { "NULL values" }
    builder.add(string(name, "name")) { column(LocalDate::class, builder) { if (valid(validity, it)) Frame.dateOf(v[it]) else null } }
}

/** Adds a column of dates with a time, in microseconds from 1970-01-01T00:00, as [builderAddDoubles]. */
@CName("molap_builder_add_datetime")
fun builderAddDateTimes(b: COpaquePointer?, name: CPointer<ByteVar>?, values: CPointer<LongVar>?, validity: CPointer<UByteVar>?): Int = status {
    val builder = builderOf(b)
    val v = requireNotNull(values) { "NULL values" }
    builder.add(string(name, "name")) { column(LocalDateTime::class, builder) { if (valid(validity, it)) Frame.dateTimeOf(v[it]) else null } }
}

/** Frees a builder that no frame was made of ([builderFinish]). */
@CName("molap_builder_free")
fun builderFree(b: COpaquePointer?) {
    b?.asStableRef<Builder>()?.dispose()
}

/** The frame of the columns added, null on an error ([lastError]). The builder is freed. */
@CName("molap_builder_finish")
fun builderFinish(b: COpaquePointer?): COpaquePointer? = frame {
    val ref = requireNotNull(b) { "NULL builder" }.asStableRef<Builder>()
    val builder = ref.get()
    ref.dispose()
    Frame.of(builder.names.toTypedArray(), builder.columns.toTypedArray())
}

// ---- shape and values ----------------------------------------------------------------------------------------------

/** The number of rows, -1 on an error ([lastError]). */
@CName("molap_height")
fun height(f: COpaquePointer?): Long = try { frameOf(f).rowCount.toLong() } catch (t: Throwable) { setError(t); -1 }

/** The number of columns, -1 on an error ([lastError]). */
@CName("molap_width")
fun width(f: COpaquePointer?): Int = try { frameOf(f).columnCount } catch (t: Throwable) { setError(t); -1 }

/**
 * The name of the column at the [index], from 0, a string to free with [releaseString]; null on an error ([lastError]).
 */
@CName("molap_column_name")
fun columnName(f: COpaquePointer?, index: Int): CPointer<ByteVar>? = try {
    wholeCString(frameOf(f).columnNames()[index], "the name of column $index")
} catch (t: Throwable) { setError(t); null }

/** The type of the column [name], a string to free with [releaseString]; null on an error ([lastError]). */
@CName("molap_column_type")
fun columnType(f: COpaquePointer?, name: CPointer<ByteVar>?): CPointer<ByteVar>? = try {
    cString(frameOf(f).columnType(string(name, "name")))
} catch (t: Throwable) { setError(t); null }

private fun validity(frame: Frame, column: String, out: CPointer<UByteVar>?) {
    if (out == null) return
    val nulls = frame.nulls(column)
    for (i in nulls.indices) out[i] = if (nulls[i]) 0u else 1u
}

/**
 * Copies the column [name] to [out] as doubles, a value per row, and to [validityOut], unless it is NULL, 1 for each
 * value and 0 for each null. Returns 0, or -1 on an error ([lastError]).
 */
@CName("molap_column_f64")
fun columnDoubles(f: COpaquePointer?, name: CPointer<ByteVar>?, out: CPointer<DoubleVar>?, validityOut: CPointer<UByteVar>?): Int = status {
    val frame = frameOf(f)
    val column = string(name, "name")
    val values = frame.exactDoubles(column)
    val o = requireNotNull(out) { "NULL out" }
    if (values.isNotEmpty()) values.usePinned { memcpy(o, it.addressOf(0), (values.size * 8L).convert()) }
    validity(frame, column, validityOut)
}

/** Copies the column [name] as 32-bit integers, as [columnDoubles]. */
@CName("molap_column_i32")
fun columnInts(f: COpaquePointer?, name: CPointer<ByteVar>?, out: CPointer<IntVar>?, validityOut: CPointer<UByteVar>?): Int = status {
    val frame = frameOf(f)
    val column = string(name, "name")
    val values = frame.exactInts(column)
    val o = requireNotNull(out) { "NULL out" }
    if (values.isNotEmpty()) values.usePinned { memcpy(o, it.addressOf(0), (values.size * 4L).convert()) }
    validity(frame, column, validityOut)
}

/** Copies the column [name] as 64-bit integers, as [columnDoubles]. */
@CName("molap_column_i64")
fun columnLongs(f: COpaquePointer?, name: CPointer<ByteVar>?, out: CPointer<LongVar>?, validityOut: CPointer<UByteVar>?): Int = status {
    val frame = frameOf(f)
    val column = string(name, "name")
    val values = frame.exactLongs(column)
    val o = requireNotNull(out) { "NULL out" }
    if (values.isNotEmpty()) values.usePinned { memcpy(o, it.addressOf(0), (values.size * 8L).convert()) }
    validity(frame, column, validityOut)
}

/** Copies the column [name] of dates as days from 1970-01-01, as [columnDoubles]. */
@CName("molap_column_date")
fun columnDates(f: COpaquePointer?, name: CPointer<ByteVar>?, out: CPointer<IntVar>?, validityOut: CPointer<UByteVar>?): Int = status {
    val frame = frameOf(f)
    val column = string(name, "name")
    val values = frame.epochDays(column)
    val o = requireNotNull(out) { "NULL out" }
    if (values.isNotEmpty()) values.usePinned { memcpy(o, it.addressOf(0), (values.size * 4L).convert()) }
    validity(frame, column, validityOut)
}

/** Copies the column [name] of dates with a time as microseconds from 1970-01-01T00:00, as [columnDoubles]. */
@CName("molap_column_datetime")
fun columnDateTimes(f: COpaquePointer?, name: CPointer<ByteVar>?, out: CPointer<LongVar>?, validityOut: CPointer<UByteVar>?): Int = status {
    val frame = frameOf(f)
    val column = string(name, "name")
    val values = frame.epochMicros(column)
    val o = requireNotNull(out) { "NULL out" }
    if (values.isNotEmpty()) values.usePinned { memcpy(o, it.addressOf(0), (values.size * 8L).convert()) }
    validity(frame, column, validityOut)
}

/** Copies the column [name] as booleans, 1 for true and 0 for false, as [columnDoubles]. */
@CName("molap_column_bool")
fun columnBooleans(f: COpaquePointer?, name: CPointer<ByteVar>?, out: CPointer<UByteVar>?, validityOut: CPointer<UByteVar>?): Int = status {
    val frame = frameOf(f)
    val column = string(name, "name")
    val values = frame.exactBooleans(column)
    val o = requireNotNull(out) { "NULL out" }
    for (i in values.indices) o[i] = if (values[i]) 1u else 0u
    validity(frame, column, validityOut)
}

/**
 * The values of a column as text, in one buffer of UTF-8 (returned, to release with molap_string_free): the value of
 * row i from offsets[i] until offsets[i + 1] (offsets has height + 1 entries), validity 0 where null.
 */
@CName("molap_column_str")
fun columnStrings(f: COpaquePointer?, name: CPointer<ByteVar>?, offsets: CPointer<LongVar>?, validityOut: CPointer<UByteVar>?): CPointer<ByteVar>? = try {
    val frame = frameOf(f)
    val column = string(name, "name")
    val values = frame.strings(column)
    val o = requireNotNull(offsets) { "NULL offsets" }
    val encoded = values.map { it?.encodeToByteArray() }
    var total = 0L
    o[0] = 0
    for (i in encoded.indices) {
        total += encoded[i]?.size ?: 0
        o[i + 1] = total
    }
    val buffer = malloc((total + 1).convert())!!.reinterpret<ByteVar>()
    var at = 0L
    for (bytes in encoded) {
        if (bytes != null && bytes.isNotEmpty()) {
            bytes.usePinned { memcpy(buffer + at, it.addressOf(0), bytes.size.convert()) }
            at += bytes.size
        }
    }
    // by address, as an index is an Int: the text may be of 2 GiB or more
    (buffer + total)!![0] = 0
    if (validityOut != null) for (i in values.indices) validityOut[i] = if (values[i] == null) 0u else 1u
    buffer
} catch (t: Throwable) { setError(t); null }

// ---- operations ----------------------------------------------------------------------------------------------------

/** [n] as a number of rows, of which a frame has at most [Int.MAX_VALUE]. */
private fun rows(n: Long): Int = n.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

/** The first [n] rows, null on an error ([lastError]). */
@CName("molap_head")
fun head(f: COpaquePointer?, n: Long): COpaquePointer? = frame { frameOf(f).head(rows(n)) }

/** The last [n] rows, null on an error ([lastError]). */
@CName("molap_tail")
fun tail(f: COpaquePointer?, n: Long): COpaquePointer? = frame { frameOf(f).tail(rows(n)) }

/** The rows from [offset], from 0, [length] of them; null on an error ([lastError]). */
@CName("molap_slice")
fun slice(f: COpaquePointer?, offset: Long, length: Long): COpaquePointer? = frame { frameOf(f).slice(rows(offset), rows(length)) }

/** The rows for which the [expression] is true, null on an error ([lastError]). */
@CName("molap_filter")
fun filter(f: COpaquePointer?, expression: CPointer<ByteVar>?): COpaquePointer? = frame { frameOf(f).filter(string(expression, "expression")) }

/**
 * The frame with the column [name] computed by the [expression], in place of one of that name; null on an error
 * ([lastError]).
 */
@CName("molap_with_column")
fun withColumn(f: COpaquePointer?, name: CPointer<ByteVar>?, expression: CPointer<ByteVar>?): COpaquePointer? =
    frame { frameOf(f).withColumn(string(name, "name"), string(expression, "expression")) }

/** The frame with the [count] columns [names] only, null on an error ([lastError]). */
@CName("molap_select")
fun select(f: COpaquePointer?, names: CPointer<CPointerVar<ByteVar>>?, count: Int): COpaquePointer? =
    frame { frameOf(f).select(*strings(names, count, "names")) }

/** The frame without the [count] columns [names], null on an error ([lastError]). */
@CName("molap_drop")
fun drop(f: COpaquePointer?, names: CPointer<CPointerVar<ByteVar>>?, count: Int): COpaquePointer? =
    frame { frameOf(f).drop(*strings(names, count, "names")) }

/** The frame with the column [from] named [to], null on an error ([lastError]). */
@CName("molap_rename")
fun rename(f: COpaquePointer?, from: CPointer<ByteVar>?, to: CPointer<ByteVar>?): COpaquePointer? =
    frame { frameOf(f).rename(string(from, "from"), string(to, "to")) }

/**
 * The rows sorted by the [count] columns [names], each in descending order where [descending] is not 0 (NULL: all
 * ascending); null on an error ([lastError]).
 */
@CName("molap_sort")
fun sort(f: COpaquePointer?, names: CPointer<CPointerVar<ByteVar>>?, descending: CPointer<UByteVar>?, count: Int): COpaquePointer? = frame {
    val columns = strings(names, count, "names")
    frameOf(f).sort(columns, if (descending == null) null else BooleanArray(count) { descending[it].toInt() != 0 })
}

/**
 * The rows with distinct values of the [count] columns [names], of all if there is none, the first of each; null on an
 * error ([lastError]).
 */
@CName("molap_unique")
fun unique(f: COpaquePointer?, names: CPointer<CPointerVar<ByteVar>>?, count: Int): COpaquePointer? =
    frame { frameOf(f).distinct(*strings(names, count, "names")) }

/** The rows without a null in the [count] columns [names], in any if there is none; null on an error ([lastError]). */
@CName("molap_drop_nulls")
fun dropNulls(f: COpaquePointer?, names: CPointer<CPointerVar<ByteVar>>?, count: Int): COpaquePointer? =
    frame { frameOf(f).dropNulls(*strings(names, count, "names")) }

/** The nulls of the column [name] replaced by a double, null on an error ([lastError]). */
@CName("molap_fill_null_f64")
fun fillNullDouble(f: COpaquePointer?, name: CPointer<ByteVar>?, value: Double): COpaquePointer? =
    frame { frameOf(f).fillNull(string(name, "name"), value) }

/** The nulls of the column [name] replaced by an integer, null on an error ([lastError]). */
@CName("molap_fill_null_i64")
fun fillNullLong(f: COpaquePointer?, name: CPointer<ByteVar>?, value: Long): COpaquePointer? =
    frame { frameOf(f).fillNull(string(name, "name"), value) }

/** The nulls of the column [name] replaced by a boolean, 0 for false; null on an error ([lastError]). */
@CName("molap_fill_null_bool")
fun fillNullBoolean(f: COpaquePointer?, name: CPointer<ByteVar>?, value: Byte): COpaquePointer? =
    frame { frameOf(f).fillNull(string(name, "name"), value.toInt() != 0) }

/** The nulls of the column [name] replaced by a date, in days from 1970-01-01; null on an error ([lastError]). */
@CName("molap_fill_null_date")
fun fillNullDate(f: COpaquePointer?, name: CPointer<ByteVar>?, epochDays: Int): COpaquePointer? =
    frame { frameOf(f).fillNull(string(name, "name"), Frame.dateOf(epochDays)) }

/**
 * The nulls of the column [name] replaced by a date with a time, in microseconds from 1970-01-01T00:00; null on an
 * error ([lastError]).
 */
@CName("molap_fill_null_datetime")
fun fillNullDateTime(f: COpaquePointer?, name: CPointer<ByteVar>?, epochMicros: Long): COpaquePointer? =
    frame { frameOf(f).fillNull(string(name, "name"), Frame.dateTimeOf(epochMicros)) }

/** The nulls of the column [name] replaced by a string, null on an error ([lastError]). */
@CName("molap_fill_null_str")
fun fillNullString(f: COpaquePointer?, name: CPointer<ByteVar>?, value: CPointer<ByteVar>?): COpaquePointer? =
    frame { frameOf(f).fillNull(string(name, "name"), string(value, "value")) }

/**
 * The rows grouped by the [keyCount] columns [keys], with the [aggregationCount] [aggregations] as
 * [org.molap.api.Frame] takes them; null on an error ([lastError]).
 */
@CName("molap_group_by")
fun groupBy(
    f: COpaquePointer?,
    keys: CPointer<CPointerVar<ByteVar>>?, keyCount: Int,
    aggregations: CPointer<CPointerVar<ByteVar>>?, aggregationCount: Int,
): COpaquePointer? = frame {
    frameOf(f).groupBy(*strings(keys, keyCount, "keys")).agg(*strings(aggregations, aggregationCount, "aggregations"))
}

/**
 * The rows of the frame joined with those of the [other] whose values in the [count] columns [rightOn] (NULL: those of
 * the same names) are equal to those in [leftOn], as [how] says (NULL: inner); a column of the [other] with a name
 * already taken gets the [suffix]. Null on an error ([lastError]).
 */
@CName("molap_join")
fun join(
    f: COpaquePointer?, other: COpaquePointer?,
    leftOn: CPointer<CPointerVar<ByteVar>>?, rightOn: CPointer<CPointerVar<ByteVar>>?, count: Int,
    how: CPointer<ByteVar>?, suffix: CPointer<ByteVar>?,
): COpaquePointer? = frame {
    val left = strings(leftOn, count, "leftOn")
    val right = if (rightOn == null) left else strings(rightOn, count, "rightOn")
    frameOf(f).join(frameOf(other), left, right, how?.toKString() ?: "inner", suffix?.toKString() ?: "_right")
}

/** The rows of the [count] [frames], one after the other; null on an error ([lastError]). */
@CName("molap_concat")
fun concat(frames: CPointer<CPointerVar<ByteVar>>?, count: Int): COpaquePointer? = frame {
    require(count > 0 && frames != null) { "No frame to concatenate" }
    val all = (0 until count).map { frameOf(frames[it]) }
    all.first().concat(*all.drop(1).toTypedArray())
}

/**
 * A row per distinct value of the [indexCount] columns [index] and a column per distinct value of the column [columns],
 * with the column [values] aggregated by [aggregate]; null on an error ([lastError]).
 */
@CName("molap_pivot")
fun pivot(
    f: COpaquePointer?, index: CPointer<CPointerVar<ByteVar>>?, indexCount: Int,
    columns: CPointer<ByteVar>?, values: CPointer<ByteVar>?, aggregate: CPointer<ByteVar>?,
): COpaquePointer? = frame {
    frameOf(f).pivot(strings(index, indexCount, "index"), string(columns, "columns"), string(values, "values"), aggregate?.toKString() ?: "sum")
}

/**
 * The [valueCount] columns [values], all but the [idCount] columns [ids] if there is none, gathered into two: the name
 * of the column and its value. Null on an error ([lastError]).
 */
@CName("molap_melt")
fun melt(
    f: COpaquePointer?, ids: CPointer<CPointerVar<ByteVar>>?, idCount: Int,
    values: CPointer<CPointerVar<ByteVar>>?, valueCount: Int,
    variableName: CPointer<ByteVar>?, valueName: CPointer<ByteVar>?,
): COpaquePointer? = frame {
    frameOf(f).melt(strings(ids, idCount, "ids"), strings(values, valueCount, "values"), variableName?.toKString() ?: "variable", valueName?.toKString() ?: "value")
}

/**
 * Each distinct value of the column [name] with the number of rows that have it, the most frequent first; null on an
 * error ([lastError]).
 */
@CName("molap_value_counts")
fun valueCounts(f: COpaquePointer?, name: CPointer<ByteVar>?): COpaquePointer? = frame { frameOf(f).valueCounts(string(name, "name")) }

/**
 * The count, mean, standard deviation, minimum, quartiles and maximum of the columns of numbers, null on an error
 * ([lastError]).
 */
@CName("molap_describe")
fun describe(f: COpaquePointer?): COpaquePointer? = frame { frameOf(f).describe() }

/** A copy of the frame, computed and independent of what it was made from; null on an error ([lastError]). */
@CName("molap_collect")
fun collect(f: COpaquePointer?): COpaquePointer? = frame { frameOf(f).collect() }

// ---- output --------------------------------------------------------------------------------------------------------

/**
 * The frame as a table of text, at most [maxRows] rows, a string to free with [releaseString]; null on an error
 * ([lastError]).
 */
@CName("molap_to_text")
fun toText(f: COpaquePointer?, maxRows: Int): CPointer<ByteVar>? = try { cString(frameOf(f).toText(maxRows).replace('\u0000', '\u2400')) } catch (t: Throwable) { setError(t); null }

/** The frame as CSV, a string to free with [releaseString]; null on an error ([lastError]). */
@CName("molap_to_csv")
fun toCsv(f: COpaquePointer?): CPointer<ByteVar>? = try { wholeCString(frameOf(f).toCsv(), "use molap_write_csv_file") } catch (t: Throwable) { setError(t); null }

/** The frame as a JSON array, a string to free with [releaseString]; null on an error ([lastError]). */
@CName("molap_to_json")
fun toJson(f: COpaquePointer?): CPointer<ByteVar>? = try { wholeCString(frameOf(f).toJson(), "use molap_column_str") } catch (t: Throwable) { setError(t); null }

/** Writes the frame as a CSV file at [path]. Returns 0, or -1 on an error ([lastError]). */
@OptIn(InternalMolapApi::class)
@CName("molap_write_csv_file")
fun writeCsvFile(f: COpaquePointer?, path: CPointer<ByteVar>?): Int = status {
    // streamed block after block rather than built as one text
    val frame = frameOf(f)
    writeFile(string(path, "path")) { write -> frame.dataFrame.writeCsvPieces(write = write) }
}

/** Writes the frame as a Parquet file at [path]. Returns 0, or -1 on an error ([lastError]). */
@CName("molap_write_parquet_file")
fun writeParquetFile(f: COpaquePointer?, path: CPointer<ByteVar>?): Int = status {
    val bytes = frameOf(f).toParquet()
    writeFile(string(path, "path")) { write -> write(bytes, bytes.size) }
}

/** The frame as the bytes of a Parquet file (returned, to release with molap_bytes_free), their number in [length]. */
@CName("molap_to_parquet")
fun toParquet(f: COpaquePointer?, length: CPointer<LongVar>?): CPointer<UByteVar>? = try {
    val bytes = frameOf(f).toParquet()
    val p = malloc(maxOf(1, bytes.size).convert())!!
    if (bytes.isNotEmpty()) bytes.usePinned { memcpy(p, it.addressOf(0), bytes.size.convert()) }
    if (length != null) length[0] = bytes.size.toLong()
    p.reinterpret<UByteVar>()
} catch (t: Throwable) { setError(t); null }
