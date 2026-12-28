/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zarr

import org.molap.array.ArraySlice
import org.molap.array.cStrides
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A node of a Zarr hierarchy: an array or a group, at [path] ("" for the root) in [store].
 *
 * @author Luc Girardin
 */
sealed class ZarrNode(val store: ZarrStore, val path: String, val zarrFormat: Int, val attributes: JsonObject) {
    /** The last part of its path. */
    val name: String get() = path.substringAfterLast('/')
}

/**
 * A group: its children, arrays and groups.
 *
 * @author Luc Girardin
 */
class ZarrGroup internal constructor(store: ZarrStore, path: String, zarrFormat: Int, attributes: JsonObject, children: List<ZarrNode>) :
    ZarrNode(store, path, zarrFormat, attributes) {
    /** The arrays and groups in this group, by their name. */
    val children: Map<String, ZarrNode> = children.associateBy { it.name }

    /** The arrays in this group. */
    val arrays: List<ZarrArray> get() = children.values.filterIsInstance<ZarrArray>()

    /** The groups in this group. */
    val groups: List<ZarrGroup> get() = children.values.filterIsInstance<ZarrGroup>()

    /** The array or group [name] in this group, null if there is none. */
    operator fun get(name: String): ZarrNode? = children[name]

    /** The node at [relativePath] ("a/b") below this group. */
    fun find(relativePath: String): ZarrNode? {
        var node: ZarrNode = this
        for (part in relativePath.split('/').filter { it.isNotEmpty() }) node = (node as? ZarrGroup)?.get(part) ?: return null
        return node
    }

    override fun toString(): String = "ZarrGroup(${path.ifEmpty { "/" }}: ${children.keys})"
}

/**
 * How the chunks of a sharded array are found in its shards (the sharding_indexed codec of Zarr 3).
 *
 * @author Luc Girardin
 */
internal class Sharding(
    val innerShape: IntArray,
    val inner: ChunkDecoder,
    val indexCodecs: List<BytesCodec>,
    val indexBytes: Int,
    val indexAtEnd: Boolean,
    /** The codecs applied to whole shards after sharding: the shard is then read whole. */
    val outer: List<BytesCodec>,
)

/**
 * An array of a Zarr hierarchy, of [shape], stored in chunks of [chunkShape] (shards, when sharded), whose elements
 * are read in any rectangular selection ([read], [readDoubles]...): only the chunks it touches are read (only the
 * inner chunks of the shards when the store reads ranges), several at a time, and the chunks decoded kept for the next
 * reads (up to [cacheBytes]). A chunk that was never written has the [fillValue] everywhere.
 *
 * @author Luc Girardin
 */
class ZarrArray internal constructor(
    store: ZarrStore,
    path: String,
    zarrFormat: Int,
    attributes: JsonObject,
    val shape: IntArray,
    val chunkShape: IntArray,
    val dataType: ZarrDataType,
    /** The fill_value of the metadata, as written. */
    val fillValue: JsonElement?,
    /** The names of the dimensions: dimension_names of Zarr 3, _ARRAY_DIMENSIONS (xarray) of Zarr 2. */
    val dimensionNames: List<String?>?,
    private val chunkKey: (IntArray) -> String,
    private val decoder: ChunkDecoder,
    private val sharding: Sharding?,
) : ZarrNode(store, path, zarrFormat, attributes) {
    /** The number of dimensions. */
    val rank: Int get() = shape.size

    /** The number of elements. */
    val size: Long get() = shape.fold(1L) { a, b -> a * b }

    /** The shape of the chunks read: the inner chunks of a sharded array. */
    val readShape: IntArray get() = sharding?.innerShape ?: chunkShape

    /** The bytes of decoded chunks kept for the reads that follow. */
    var cacheBytes: Long = 64L shl 20

    /** The number of chunks read from the store, for the tests and benchmarks. */
    var chunksRead: Int = 0
        private set

    private val prefix = if (path.isEmpty()) "" else "$path/"
    private val fillNumber = fillNumber(fillValue, dataType)
    private val cacheLock = Mutex()
    private val cache = LinkedHashMap<String, DecodedChunk>()
    private var cached = 0L
    private val shardIndexes = HashMap<String, LongArray?>()
    private val shards = LinkedHashMap<String, ByteArray?>()

    override fun toString(): String = "ZarrArray(${path.ifEmpty { "/" }}: ${shape.toList()} $dataType, chunks ${chunkShape.toList()})"

    /** The elements of [selection] (all of them when null) as numbers, in C order. */
    suspend fun readDoubles(selection: List<ArraySlice>? = null): DoubleArray =
        read(selection, { DoubleArray(it) }) { out, o, values, i -> out[o] = values.double(i) }

    /** The elements of [selection] as long integers (dates and int64 exactly), in C order. */
    suspend fun readLongs(selection: List<ArraySlice>? = null): LongArray =
        read(selection, { LongArray(it) }) { out, o, values, i -> out[o] = values.long(i) }

    /** The elements of [selection] as strings, in C order. */
    suspend fun readStrings(selection: List<ArraySlice>? = null): Array<String?> =
        read(selection, { arrayOfNulls<String>(it) }) { out, o, values, i -> out[o] = values.string(i) }

    /** The selection of every element. */
    fun all(): List<ArraySlice> = shape.map { ArraySlice.all(it) }

    /**
     * Reads [selection] (one slice per dimension, all of them when null) into the container that [create] makes for
     * its number of elements, [set] storing each one at its place in C order.
     */
    suspend fun <T> read(selection: List<ArraySlice>?, create: (Int) -> T, set: ElementSetter<T>): T {
        val slices = (selection ?: all()).mapIndexed { k, s -> ArraySlice(s.start, minOf(s.stop, shape[k]), s.step) }
        require(slices.size == rank) { "${slices.size} slices for $rank dimensions" }
        val counts = IntArray(rank) { slices[it].count }
        val total = counts.fold(1L) { a, b -> a * b }
        require(total <= Int.MAX_VALUE) { "$total elements: select fewer" }
        val out = create(total.toInt())
        if (total == 0L) return out
        val outStrides = cStrides(counts)
        val unit = readShape
        // For each dimension, the chunks touched, and in each the positions of the output and the indices in the chunk
        class Touched(val chunk: Int, val positions: IntArray, val locals: IntArray)
        val touched = Array(rank) { k ->
            val byChunk = LinkedHashMap<Int, Pair<MutableList<Int>, MutableList<Int>>>()
            for (p in 0 until counts[k]) {
                val index = slices[k][p]
                val entry = byChunk.getOrPut(index / unit[k]) { mutableListOf<Int>() to mutableListOf() }
                entry.first += p
                entry.second += index % unit[k]
            }
            byChunk.map { (c, l) -> Touched(c, l.first.toIntArray(), l.second.toIntArray()) }
        }
        val semaphore = Semaphore(16)
        withContext(Dispatchers.Default) {
            coroutineScope {
                val choice = IntArray(rank)
                while (true) {
                    val parts = Array(rank) { touched[it][choice[it]] }
                    launch {
                        val chunk = semaphore.withPermit { chunk(IntArray(rank) { parts[it].chunk }) }
                        val reader = ChunkReader(chunk.values)
                        val strides = chunk.strides
                        // Every combination of the positions of this chunk
                        val at = IntArray(rank)
                        while (true) {
                            var o = 0
                            var v = 0
                            for (k in 0 until rank) {
                                o += parts[k].positions[at[k]] * outStrides[k]
                                v += parts[k].locals[at[k]] * strides[k]
                            }
                            set.set(out, o, reader, v)
                            var k = rank - 1
                            while (k >= 0) {
                                if (++at[k] < parts[k].positions.size) break
                                at[k] = 0
                                k--
                            }
                            if (k < 0) break
                        }
                    }
                    var k = rank - 1
                    while (k >= 0) {
                        if (++choice[k] < touched[k].size) break
                        choice[k] = 0
                        k--
                    }
                    if (k < 0) break
                }
            }
        }
        return out
    }

    /** The chunk (inner chunk when sharded) at [coords] of the grid of [readShape], decoded. */
    private suspend fun chunk(coords: IntArray): DecodedChunk {
        val id = coords.joinToString(",")
        cacheLock.withLock {
            cache.remove(id)?.let { cache[id] = it; return it }
        }
        val decoded = load(coords)
        cacheLock.withLock {
            if (cache.put(id, decoded) == null) cached += decoded.bytes
            while (cached > cacheBytes && cache.size > 1) {
                val eldest = cache.keys.first()
                cached -= cache.remove(eldest)!!.bytes
            }
        }
        return decoded
    }

    private fun fill(shape: IntArray): DecodedChunk {
        val n = shape.fold(1) { a, b -> a * b }
        val text = fillValue?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }
        val integer = if (fillNumber.isNaN() || fillNumber.isInfinite()) 0L else fillNumber.toLong()
        return DecodedChunk(ChunkValues.Constant(n, fillNumber, integer, text), cStrides(shape))
    }

    private suspend fun load(coords: IntArray): DecodedChunk {
        val sharding = sharding ?: run {
            chunksRead++
            val bytes = store.get(prefix + chunkKey(coords)) ?: return fill(chunkShape)
            return decoder.decode(bytes, chunkShape)
        }
        val inner = sharding.innerShape
        val perShard = IntArray(rank) { chunkShape[it] / inner[it] }
        val shardCoords = IntArray(rank) { coords[it] / perShard[it] }
        var local = 0
        for (k in 0 until rank) local = local * perShard[k] + coords[k] % perShard[k]
        val key = prefix + chunkKey(shardCoords)
        val count = perShard.fold(1) { a, b -> a * b }
        chunksRead++
        if (sharding.outer.isEmpty()) {
            // The index, then only the inner chunk, by ranges
            val index = shardIndex(key) { store.run { if (sharding.indexAtEnd) getSuffix(key, sharding.indexBytes) else getRange(key, 0, sharding.indexBytes) } }
                ?: return fill(inner)
            val offset = index[2 * local]
            val length = index[2 * local + 1]
            if (offset == -1L && length == -1L) return fill(inner)
            val bytes = store.getRange(key, offset, length.toInt()) ?: return fill(inner)
            return sharding.inner.decode(bytes, inner)
        }
        // A shard compressed as a whole: read whole, once
        val shard = cacheLock.withLock { if (key in shards) shards[key] else null } ?: run {
            var bytes = store.get(key)
            if (bytes != null) for (codec in sharding.outer.asReversed()) bytes = codec.decode(bytes!!)
            cacheLock.withLock {
                shards[key] = bytes
                while (shards.size > 8) shards.remove(shards.keys.first())
            }
            bytes
        } ?: return fill(inner)
        val indexBytes = if (sharding.indexAtEnd) shard.copyOfRange(shard.size - sharding.indexBytes, shard.size) else shard.copyOf(sharding.indexBytes)
        val index = decodeIndex(indexBytes, count, sharding)
        val offset = index[2 * local]
        val length = index[2 * local + 1]
        if (offset == -1L && length == -1L) return fill(inner)
        return sharding.inner.decode(shard.copyOfRange(offset.toInt(), (offset + length).toInt()), inner)
    }

    private suspend fun shardIndex(key: String, read: suspend () -> ByteArray?): LongArray? {
        cacheLock.withLock { if (key in shardIndexes) return shardIndexes[key] }
        val count = IntArray(rank) { chunkShape[it] / sharding!!.innerShape[it] }.fold(1) { a, b -> a * b }
        val index = read()?.let { decodeIndex(it, count, sharding!!) }
        cacheLock.withLock { shardIndexes[key] = index }
        return index
    }

    private fun decodeIndex(bytes: ByteArray, count: Int, sharding: Sharding): LongArray {
        var data = bytes
        for (codec in sharding.indexCodecs.asReversed()) data = codec.decode(data)
        return LongArray(2 * count) {
            var value = 0L
            for (b in 7 downTo 0) value = (value shl 8) or (data[it * 8 + b].toLong() and 0xff)
            value
        }
    }

    companion object {
        internal fun v3(store: ZarrStore, path: String, metadata: JsonObject): ZarrArray {
            val shape = metadata["shape"]!!.jsonArray.map { it.jsonPrimitive.intOrNull!! }.toIntArray()
            val type = ZarrDataType.parseV3(metadata["data_type"]!!)
            val grid = metadata["chunk_grid"]!!.jsonObject
            require(grid["name"]?.jsonPrimitive?.contentOrNull == "regular") { "Chunk grid ${grid["name"]} is not supported" }
            val chunks = grid["configuration"]!!.jsonObject["chunk_shape"]!!.jsonArray.map { it.jsonPrimitive.intOrNull!! }.toIntArray()
            val encoding = metadata["chunk_key_encoding"]?.jsonObject
            val v2Keys = encoding?.get("name")?.jsonPrimitive?.contentOrNull == "v2"
            val separator = encoding?.get("configuration")?.jsonObject?.get("separator")?.jsonPrimitive?.contentOrNull ?: if (v2Keys) "." else "/"
            val key: (IntArray) -> String = if (v2Keys) {
                { c -> if (c.isEmpty()) "0" else c.joinToString(separator) }
            } else {
                { c -> if (c.isEmpty()) "c" else "c" + separator + c.joinToString(separator) }
            }
            val codecs = metadata["codecs"]!!.jsonArray.map { it.jsonObject }
            val shardAt = codecs.indexOfFirst { it["name"]?.jsonPrimitive?.contentOrNull == "sharding_indexed" }
            val decoder: ChunkDecoder
            var sharding: Sharding? = null
            if (shardAt >= 0) {
                if (shardAt > 0) throw UnsupportedZarrException("Codecs before sharding_indexed are not supported")
                val configuration = codecs[shardAt]["configuration"]!!.jsonObject
                val inner = configuration["chunk_shape"]!!.jsonArray.map { it.jsonPrimitive.intOrNull!! }.toIntArray()
                val indexCodecs = configuration["index_codecs"]?.jsonArray?.map { it.jsonObject } ?: emptyList()
                var indexBytes = inner.indices.fold(1) { a, k -> a * (chunks[k] / inner[k]) } * 16
                val indexDecoders = mutableListOf<BytesCodec>()
                for (codec in indexCodecs) {
                    when (val name = codec["name"]!!.jsonPrimitive.content) {
                        "bytes" -> require(codec["configuration"]?.jsonObject?.get("endian")?.jsonPrimitive?.contentOrNull != "big") { "Big-endian shard index" }
                        "crc32c" -> {
                            indexBytes += 4
                            indexDecoders += bytesCodec(name, null)
                        }
                        else -> throw UnsupportedZarrException("The index codec $name is not supported")
                    }
                }
                decoder = V3Decoder.of(type, configuration["codecs"]!!.jsonArray.map { it.jsonObject })
                sharding = Sharding(
                    inner, decoder, indexDecoders, indexBytes,
                    configuration["index_location"]?.jsonPrimitive?.contentOrNull != "start",
                    codecs.drop(shardAt + 1).map { bytesCodec(it["name"]!!.jsonPrimitive.content, it["configuration"] as? JsonObject) },
                )
            } else {
                decoder = V3Decoder.of(type, codecs)
            }
            val names = (metadata["dimension_names"] as? JsonArray)?.map { (it as? JsonNull)?.let { null } ?: it.jsonPrimitive.contentOrNull }
            return ZarrArray(
                store, path, 3, metadata["attributes"] as? JsonObject ?: JsonObject(emptyMap()), shape, chunks, type,
                metadata["fill_value"], names, key, decoder, sharding,
            )
        }

        internal fun v2(store: ZarrStore, path: String, zarray: JsonObject, zattrs: JsonObject?): ZarrArray {
            val shape = zarray["shape"]!!.jsonArray.map { it.jsonPrimitive.intOrNull!! }.toIntArray()
            val chunks = zarray["chunks"]!!.jsonArray.map { it.jsonPrimitive.intOrNull!! }.toIntArray()
            val dtype = zarray["dtype"]!!
            if (dtype is JsonArray) throw UnsupportedZarrException("Structured dtypes are not supported")
            val (type, bigEndian) = ZarrDataType.parseV2(dtype.jsonPrimitive.content)
            val separator = zarray["dimension_separator"]?.jsonPrimitive?.contentOrNull ?: "."
            val decoder = V2Decoder.of(type, bigEndian, zarray["order"]?.jsonPrimitive?.contentOrNull, zarray["compressor"], zarray["filters"])
            val attributes = zattrs ?: JsonObject(emptyMap())
            val names = (attributes["_ARRAY_DIMENSIONS"] as? JsonArray)?.map { it.jsonPrimitive.contentOrNull }
            return ZarrArray(
                store, path, 2, attributes, shape, chunks, type, zarray["fill_value"], names,
                { c -> if (c.isEmpty()) "0" else c.joinToString(separator) }, decoder, null,
            )
        }
    }
}

/**
 * Stores the element at index i of a chunk at index o of the output: an interface rather than a function type, whose
 * call boxed both indices for each element.
 *
 * @author Luc Girardin
 */
fun interface ElementSetter<T> {
    /** Stores the element [i] of [values] at the index [o] of [out]. */
    fun set(out: T, o: Int, values: ChunkReader, i: Int)
}

/**
 * Reads the elements of a decoded chunk, by their index among its values.
 *
 * @author Luc Girardin
 */
class ChunkReader internal constructor(private val values: ChunkValues) {
    /** The element [i] as a double. */
    fun double(i: Int): Double = values.double(i)
    /** The element [i] as a long. */
    fun long(i: Int): Long = values.long(i)
    /** The element [i] as a text, null if it is missing. */
    fun string(i: Int): String? = values.string(i)
}

/**
 * Opens Zarr hierarchies.
 *
 * @author Luc Girardin
 */
object Zarr {
    private val json = Json { isLenient = true; allowSpecialFloatingPointValues = true }

    private fun parse(bytes: ByteArray): JsonObject = json.parseToJsonElement(bytes.decodeToString()).jsonObject

    /**
     * The array or group at [path] of [store], of Zarr 3 (zarr.json) or 2 (.zarray, .zgroup), its hierarchy read from
     * its consolidated metadata when it has some (zarr.json of Zarr 3, .zmetadata of Zarr 2), else by listing the store.
     */
    suspend fun open(store: ZarrStore, path: String = ""): ZarrNode {
        val p = path.trim('/')
        val prefix = if (p.isEmpty()) "" else "$p/"
        store.get(prefix + "zarr.json")?.let { return v3Node(store, p, parse(it), null) }
        store.get(prefix + ".zmetadata")?.let { consolidated ->
            val metadata = parse(consolidated)["metadata"]!!.jsonObject
            return v2FromConsolidated(store, p, metadata, "")
        }
        store.get(prefix + ".zarray")?.let { zarray ->
            return ZarrArray.v2(store, p, parse(zarray), store.get(prefix + ".zattrs")?.let { parse(it) })
        }
        store.get(prefix + ".zgroup")?.let {
            val attributes = store.get(prefix + ".zattrs")?.let { parse(it) } ?: JsonObject(emptyMap())
            val children = store.list(prefix)?.filter { !it.startsWith(".") && it != "zarr.json" }?.mapNotNull { child ->
                runCatching { open(store, prefix + child) }.getOrNull()
            } ?: emptyList()
            return ZarrGroup(store, p, 2, attributes, children)
        }
        throw IllegalArgumentException("No Zarr array or group at ${store.description}${if (p.isEmpty()) "" else "/$p"}")
    }

    /** The node of a zarr.json, its children from [consolidated] (relative paths to metadata) when known. */
    private suspend fun v3Node(store: ZarrStore, path: String, metadata: JsonObject, consolidated: Map<String, JsonObject>?): ZarrNode {
        if (metadata["node_type"]?.jsonPrimitive?.contentOrNull == "array") return ZarrArray.v3(store, path, metadata)
        val attributes = metadata["attributes"] as? JsonObject ?: JsonObject(emptyMap())
        val own = (metadata["consolidated_metadata"] as? JsonObject)?.get("metadata")?.jsonObject?.mapValues { it.value.jsonObject }
        val all = consolidated ?: own?.takeIf { it.isNotEmpty() }
        val prefix = if (path.isEmpty()) "" else "$path/"
        val children = if (all != null) {
            all.filterKeys { '/' !in it }.map { (name, child) ->
                val below = all.filterKeys { it.startsWith("$name/") }.mapKeys { it.key.removePrefix("$name/") }
                v3Node(store, prefix + name, child, below)
            }
        } else {
            store.list(prefix)?.filter { it != "zarr.json" && it != "c" }?.mapNotNull { child ->
                store.get("$prefix$child/zarr.json")?.let { v3Node(store, prefix + child, parse(it), null) }
            } ?: emptyList()
        }
        return ZarrGroup(store, path, 3, attributes, children)
    }

    /** The node at [relative] of the consolidated metadata of Zarr 2 of the group at [root]. */
    private fun v2FromConsolidated(store: ZarrStore, root: String, metadata: JsonObject, relative: String): ZarrNode {
        val prefix = if (relative.isEmpty()) "" else "$relative/"
        val path = listOf(root, relative).filter { it.isNotEmpty() }.joinToString("/")
        val attributes = metadata[prefix + ".zattrs"] as? JsonObject
        (metadata[prefix + ".zarray"] as? JsonObject)?.let { return ZarrArray.v2(store, path, it, attributes) }
        val children = metadata.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
            .filter { it.endsWith("/.zarray") || it.endsWith("/.zgroup") }.map { it.substringBeforeLast('/') }
            .filter { '/' !in it }.distinct()
            .map { v2FromConsolidated(store, root, metadata, prefix + it) }
        return ZarrGroup(store, path, 2, attributes ?: JsonObject(emptyMap()), children)
    }
}
