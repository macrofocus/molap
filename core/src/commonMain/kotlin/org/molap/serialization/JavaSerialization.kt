/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.serialization

/**
 * A java.lang.Class written in the stream (TC_CLASS).
 *
 * @author Luc Girardin
 */
class JavaClass(val name: String) {
    override fun toString(): String = name
}

/**
 * A java.util.Date (or java.sql.Date/Timestamp) of the stream: milliseconds since 1970 (UTC).
 *
 * @author Luc Girardin
 */
class JavaDate(val time: Long) {
    override fun equals(other: Any?): Boolean = other is JavaDate && other.time == time

    override fun hashCode(): Int = time.hashCode()

    override fun toString(): String = "JavaDate($time)"
}

/**
 * A java.awt.Color of the stream (or a StringColor of the Java applications): its ARGB value, as the Parquet of molap
 * stores it (its stored type Color).
 *
 * @author Luc Girardin
 */
class JavaColor(val argb: Int) {
    override fun equals(other: Any?): Boolean = other is JavaColor && other.argb == argb

    override fun hashCode(): Int = argb

    override fun toString(): String = "#" + (argb and 0xFFFFFF).toString(16).padStart(6, '0')
}

/**
 * A constant of a Java enum (TC_ENUM).
 *
 * @author Luc Girardin
 */
class JavaEnum(val className: String, val name: String) {
    override fun toString(): String = name
}

/**
 * A serializable object of the stream other than the ones read as Kotlin values: its [fields] by name (those of all
 * its classes, from the topmost superclass down), and what the readers of [SerializationInput.writeMethods] read from
 * the data its classes wrote with a writeObject method, by class name.
 *
 * @author Luc Girardin
 */
class JavaObject(val className: String, val fields: Map<String, Any?>, val written: Map<String, Any?> = emptyMap()) {
    override fun toString(): String = className
}

/**
 * An externalizable object whose class has no reader: its content is skipped.
 *
 * @author Luc Girardin
 */
class SkippedExternal(val className: String) {
    override fun toString(): String = className
}

/**
 * Reads the Java serialization protocol (the stream of ObjectOutputStream, as documented in the Java Object
 * Serialization Specification, chapter 6) without Java serialization, so that it also runs in the browser: strings,
 * classes, enums, arrays, java.util.Date, the boxed primitives, the other serializable objects as [JavaObject]s (their
 * fields), and the externalizable objects that [externals] knows how to read from their block data.
 *
 * @param externals the readers of externalizable objects by class name, reading their content in block data mode
 *                  (the [readInt], [readUTF], [readObject]... of their readExternal); the others are [SkippedExternal]
 * @param writeMethods the readers of the data written by the writeObject method of serializable classes, by class
 *                     name, after their fields; the data of the others is skipped
 * @param classes told of each class description read: its name, serialVersionUID and flags, as for an inventory
 * @author Luc Girardin
 */
class SerializationInput(
    private val bytes: ByteArray,
    private val externals: Map<String, (SerializationInput) -> Any?> = emptyMap(),
    private val writeMethods: Map<String, (SerializationInput) -> Any?> = emptyMap(),
    private val classes: ((name: String, serialVersionUID: Long, flags: Int) -> Unit)? = null,
    offset: Int = 0,
) {
    private var position = offset
    private val handles = ArrayList<Any?>()

    /** The bytes left in the current block of data, in block data mode. */
    private var blockRemaining = 0

    init {
        val magic = readUnsignedShortRaw()
        val version = readUnsignedShortRaw()
        require(magic == STREAM_MAGIC && version == STREAM_VERSION) { "Not a Java serialization stream" }
    }

    /** Whether the stream has more content (objects or data) to read. */
    val hasMore: Boolean get() = blockRemaining > 0 || position < bytes.size

    /** The bytes left in the stream. */
    private val remaining: Int get() = bytes.size - position

    // Without overflow: a length read from the stream may be anything
    private fun ensureRaw(count: Int) {
        if (count < 0 || count > remaining) throw IllegalArgumentException("Unexpected end of the file")
    }

    /**
     * Checks that [count] elements of at least [bytesEach] bytes each can be in what is left of the stream, before
     * allocating them: a length read from the stream cannot allocate more than the stream could fill.
     */
    private fun ensureElements(count: Int, bytesEach: Int) {
        if (count < 0 || count.toLong() * bytesEach > remaining) throw IllegalArgumentException("Unexpected end of the file: $count elements at ${position}")
    }

    private fun readByteRaw(): Int {
        ensureRaw(1)
        return bytes[position++].toInt() and 0xFF
    }

    private fun readUnsignedShortRaw(): Int {
        ensureRaw(2)
        val p = position
        position += 2
        return ((bytes[p].toInt() and 0xFF) shl 8) or (bytes[p + 1].toInt() and 0xFF)
    }

    private fun readIntRaw(): Int {
        ensureRaw(4)
        val p = position
        position += 4
        return ((bytes[p].toInt() and 0xFF) shl 24) or ((bytes[p + 1].toInt() and 0xFF) shl 16) or
            ((bytes[p + 2].toInt() and 0xFF) shl 8) or (bytes[p + 3].toInt() and 0xFF)
    }

    private fun readLongRaw(): Long = (readIntRaw().toLong() shl 32) or (readIntRaw().toLong() and 0xFFFFFFFFL)

    private fun readUtfRaw(length: Int): String {
        ensureRaw(length)
        val start = position
        position += length
        return decodeModifiedUtf8(bytes, start, length)
    }

    // Block data mode, for the content of externalizable objects and of writeObject methods

    /** Makes sure the current block has data, reading the header of the next block if needed. */
    private fun nextBlock() {
        while (blockRemaining == 0) {
            when (val tc = readByteRaw()) {
                TC_BLOCKDATA -> blockRemaining = readByteRaw()
                TC_BLOCKDATALONG -> blockRemaining = readIntRaw().also(::ensureRaw)
                else -> throw IllegalArgumentException("Expected data, found ${tc.toString(16)} at ${position - 1}")
            }
        }
    }

    private fun nextBlockByte(): Int {
        nextBlock()
        blockRemaining--
        return readByteRaw()
    }

    /** Whether the [count] next bytes of data are all in the current block, to read them directly. */
    private fun inBlock(count: Int): Boolean {
        if (blockRemaining == 0) nextBlock()
        return if (blockRemaining >= count) {
            blockRemaining -= count
            true
        } else {
            false
        }
    }

    /** Reads a boolean from the block data. */
    fun readBoolean(): Boolean = nextBlockByte() != 0

    /** Reads a byte from the block data. */
    fun readByte(): Byte = nextBlockByte().toByte()

    /** Reads an unsigned byte from the block data. */
    fun readUnsignedByte(): Int = nextBlockByte()

    /** Reads a 16-bit integer from the block data. */
    fun readShort(): Short = readUnsignedShort().toShort()

    /** Reads an unsigned 16-bit integer from the block data. */
    fun readUnsignedShort(): Int = if (inBlock(2)) readUnsignedShortRaw() else (nextBlockByte() shl 8) or nextBlockByte()

    /** Reads a character from the block data. */
    fun readChar(): Char = readUnsignedShort().toChar()

    /** Reads a 32-bit integer from the block data. */
    fun readInt(): Int = if (inBlock(4)) {
        readIntRaw()
    } else {
        (nextBlockByte() shl 24) or (nextBlockByte() shl 16) or (nextBlockByte() shl 8) or nextBlockByte()
    }

    /** Reads a 64-bit integer from the block data. */
    fun readLong(): Long = if (inBlock(8)) readLongRaw() else (readInt().toLong() shl 32) or (readInt().toLong() and 0xFFFFFFFFL)

    /** Reads a float from the block data. */
    fun readFloat(): Float = Float.fromBits(readInt())

    /** Reads a double from the block data. */
    fun readDouble(): Double = Double.fromBits(readLong())

    /** The modified UTF-8 of DataOutput.writeUTF, which may span blocks. */
    fun readUTF(): String {
        val length = readUnsignedShort()
        if (inBlock(length)) return readUtfRaw(length)
        ensureElements(length, 1)
        val utf = ByteArray(length) { nextBlockByte().toByte() }
        return decodeModifiedUtf8(utf, 0, length)
    }

    /** Reads [count] bytes of data. */
    fun readFully(count: Int): ByteArray {
        ensureElements(count, 1)
        return ByteArray(count) { nextBlockByte().toByte() }
    }

    /** Reads an object in block data mode, after the data before it. */
    fun readObject(): Any? {
        require(blockRemaining == 0) { "Expected an object, found data" }
        return readContent()
    }

    /** Skips what remains of the content of an object in block data mode, until its end marker. */
    private fun skipToEndBlockData() {
        ensureRaw(blockRemaining)
        position += blockRemaining
        blockRemaining = 0
        while (true) {
            when (peek()) {
                TC_ENDBLOCKDATA -> {
                    position++
                    return
                }
                // The length is read before moving past the block (position += readByteRaw() would add it to the
                // position before the length)
                TC_BLOCKDATA -> {
                    position++
                    val length = readByteRaw()
                    ensureRaw(length)
                    position += length
                }
                TC_BLOCKDATALONG -> {
                    position++
                    val length = readIntRaw()
                    ensureRaw(length)
                    position += length
                }
                else -> readContent()
            }
        }
    }

    private fun peek(): Int {
        ensureRaw(1)
        return bytes[position].toInt() and 0xFF
    }

    private fun newHandle(value: Any?): Int {
        handles.add(value)
        return handles.size - 1
    }

    private fun handle(): Any? {
        val index = readIntRaw() - BASE_WIRE_HANDLE
        if (index !in handles.indices) throw IllegalArgumentException("Invalid reference $index")
        return handles[index]
    }

    /** Reads the next object of the stream. */
    fun readContent(): Any? = when (val tc = readByteRaw()) {
        TC_NULL -> null
        TC_REFERENCE -> handle().let { if (it is Placeholder) it.value else it }
        TC_STRING -> readUtfRaw(readUnsignedShortRaw()).also { newHandle(it) }
        TC_LONGSTRING -> readUtfRaw(readLongRaw().let { if (it in 0..remaining) it.toInt() else -1 }).also { newHandle(it) }
        TC_OBJECT -> readNewObject()
        TC_CLASS -> {
            val desc = readClassDesc()
            JavaClass(desc?.name ?: "").also { newHandle(it) }
        }
        TC_ARRAY -> readNewArray()
        TC_ENUM -> {
            val desc = readClassDesc() ?: throw IllegalArgumentException("Enum without class")
            val handle = newHandle(null)
            // The enum class itself, rather than the class of a constant with a body
            val enumClass = if (desc.superClass?.name == "java.lang.Enum") desc.name else desc.superClass?.name ?: desc.name
            JavaEnum(enumClass, readContent() as String).also { handles[handle] = it }
        }
        TC_CLASSDESC -> readClassDescBody()
        TC_PROXYCLASSDESC -> readProxyClassDescBody()
        TC_RESET -> {
            handles.clear()
            readContent()
        }
        else -> throw IllegalArgumentException("Unsupported content ${tc.toString(16)} at ${position - 1}")
    }

    /** A class description of the stream: its name, flags, fields and superclass. */
    private class ClassDesc(val name: String, val flags: Int, val fields: List<Pair<Char, String>>, var superClass: ClassDesc?)

    /** The handle of an object being read, so that the objects it contains can refer to it once it is known. */
    private class Placeholder(var value: Any? = null)

    private fun readClassDesc(): ClassDesc? = when (val tc = readByteRaw()) {
        TC_NULL -> null
        TC_REFERENCE -> handle() as ClassDesc
        TC_CLASSDESC -> readClassDescBody()
        TC_PROXYCLASSDESC -> readProxyClassDescBody()
        else -> throw IllegalArgumentException("Expected a class description, found ${tc.toString(16)} at ${position - 1}")
    }

    private fun readClassDescBody(): ClassDesc {
        val name = readUtfRaw(readUnsignedShortRaw())
        val serialVersionUID = readLongRaw()
        val handle = newHandle(null)
        val flags = readByteRaw()
        val count = readUnsignedShortRaw()
        val fields = ArrayList<Pair<Char, String>>(count)
        repeat(count) {
            val type = readByteRaw().toChar()
            val fieldName = readUtfRaw(readUnsignedShortRaw())
            // The class name of an object field
            if (type == 'L' || type == '[') readContent()
            fields.add(type to fieldName)
        }
        val desc = ClassDesc(name, flags, fields, null)
        handles[handle] = desc
        classes?.invoke(name, serialVersionUID, flags)
        // The class annotation
        skipToEndBlockData()
        desc.superClass = readClassDesc()
        return desc
    }

    private fun readProxyClassDescBody(): ClassDesc {
        val handle = newHandle(null)
        val interfaceCount = readIntRaw()
        ensureElements(interfaceCount, 2)
        val interfaces = List(interfaceCount) { readUtfRaw(readUnsignedShortRaw()) }
        val desc = ClassDesc("\$Proxy(${interfaces.joinToString()})", SC_SERIALIZABLE, emptyList(), null)
        handles[handle] = desc
        skipToEndBlockData()
        desc.superClass = readClassDesc()
        return desc
    }

    private fun readNewArray(): Any? {
        val desc = readClassDesc() ?: throw IllegalArgumentException("Array without class")
        val handle = newHandle(null)
        val size = readIntRaw()
        // The least each element takes in the stream (an object, TC_NULL or a reference: a byte at least)
        ensureElements(size, when (desc.name) { "[S", "[C" -> 2; "[I", "[F" -> 4; "[J", "[D" -> 8; else -> 1 })
        val array: Any = when (desc.name) {
            "[B" -> {
                ensureRaw(size)
                bytes.copyOfRange(position, position + size).also { position += size }
            }
            "[Z" -> BooleanArray(size) { readByteRaw() != 0 }
            "[S" -> ShortArray(size) { readUnsignedShortRaw().toShort() }
            "[C" -> CharArray(size) { readUnsignedShortRaw().toChar() }
            "[I" -> IntArray(size) { readIntRaw() }
            "[J" -> LongArray(size) { readLongRaw() }
            "[F" -> FloatArray(size) { Float.fromBits(readIntRaw()) }
            "[D" -> DoubleArray(size) { Double.fromBits(readLongRaw()) }
            else -> arrayOfNulls<Any?>(size).also { elements ->
                // Set before reading the elements, which may refer to the array
                handles[handle] = elements
                for (i in 0 until size) elements[i] = readContent()
            }
        }
        handles[handle] = array
        return array
    }

    private fun readNewObject(): Any? {
        val desc = readClassDesc() ?: throw IllegalArgumentException("Object without class")
        val placeholder = Placeholder()
        val handle = newHandle(placeholder)
        val value: Any? = if (desc.flags and SC_EXTERNALIZABLE != 0) {
            require(desc.flags and SC_BLOCK_DATA != 0) { "Unsupported external format of ${desc.name}" }
            val reader = externals[desc.name]
            val data = reader?.invoke(this) ?: SkippedExternal(desc.name)
            skipToEndBlockData()
            data
        } else {
            // Serializable: the fields of each class, from the topmost superclass down
            val hierarchy = generateSequence(desc) { it.superClass }.toList().asReversed()
            val fields = LinkedHashMap<String, Any?>()
            val written = LinkedHashMap<String, Any?>()
            var date: Long? = null
            for (c in hierarchy) {
                for ((type, name) in c.fields) fields[name] = readFieldRaw(type)
                if (c.flags and SC_WRITE_METHOD != 0) {
                    when {
                        c.name == "java.util.Date" -> date = readLong()
                        else -> writeMethods[c.name]?.let { written[c.name] = it(this) }
                    }
                    skipToEndBlockData()
                }
            }
            when {
                date != null -> JavaDate(date)
                desc.name in BOXES -> fields["value"]
                else -> JavaObject(desc.name, fields, written)
            }
        }
        placeholder.value = value
        handles[handle] = value
        return value
    }

    private fun readFieldRaw(type: Char): Any? = when (type) {
        'B' -> readByteRaw().toByte()
        'Z' -> readByteRaw() != 0
        'C' -> readUnsignedShortRaw().toChar()
        'S' -> readUnsignedShortRaw().toShort()
        'I' -> readIntRaw()
        'F' -> Float.fromBits(readIntRaw())
        'J' -> readLongRaw()
        'D' -> Double.fromBits(readLongRaw())
        'L', '[' -> readContent()
        else -> throw IllegalArgumentException("Unsupported field type $type")
    }

    companion object {
        /** The two bytes that a stream starts with. */
        const val STREAM_MAGIC = 0xACED
        /** The version of the format, after the [STREAM_MAGIC]. */
        const val STREAM_VERSION = 5
        private const val TC_NULL = 0x70
        private const val TC_REFERENCE = 0x71
        private const val TC_CLASSDESC = 0x72
        private const val TC_OBJECT = 0x73
        private const val TC_STRING = 0x74
        private const val TC_ARRAY = 0x75
        private const val TC_CLASS = 0x76
        private const val TC_BLOCKDATA = 0x77
        private const val TC_ENDBLOCKDATA = 0x78
        private const val TC_RESET = 0x79
        private const val TC_BLOCKDATALONG = 0x7A
        private const val TC_LONGSTRING = 0x7C
        private const val TC_PROXYCLASSDESC = 0x7D
        private const val TC_ENUM = 0x7E
        private const val BASE_WIRE_HANDLE = 0x7E0000
        /** The flag of a class that writes data of its own after its fields. */
        const val SC_WRITE_METHOD = 0x01
        /** The flag of a class that is `Serializable`. */
        const val SC_SERIALIZABLE = 0x02
        /** The flag of a class that is `Externalizable`. */
        const val SC_EXTERNALIZABLE = 0x04
        /** The flag of an `Externalizable` class whose data is in blocks. */
        const val SC_BLOCK_DATA = 0x08

        /** The boxed primitives, read as their value. */
        private val BOXES = setOf(
            "java.lang.Double", "java.lang.Float", "java.lang.Long", "java.lang.Integer", "java.lang.Short",
            "java.lang.Byte", "java.lang.Boolean", "java.lang.Character",
        )

        /** Whether [bytes] start with a Java serialization stream. */
        fun isSerialization(bytes: ByteArray): Boolean =
            bytes.size >= 4 && bytes[0] == 0xAC.toByte() && bytes[1] == 0xED.toByte() && bytes[2] == 0.toByte() && bytes[3] == STREAM_VERSION.toByte()

        /** The modified UTF-8 of DataOutput.writeUTF. */
        fun decodeModifiedUtf8(bytes: ByteArray, start: Int, length: Int): String {
            val result = StringBuilder(length)
            var i = start
            val end = start + length
            while (i < end) {
                val b = bytes[i].toInt() and 0xFF
                when {
                    b < 0x80 -> {
                        result.append(b.toChar())
                        i++
                    }
                    b < 0xE0 -> {
                        result.append((((b and 0x1F) shl 6) or (bytes[i + 1].toInt() and 0x3F)).toChar())
                        i += 2
                    }
                    else -> {
                        result.append((((b and 0x0F) shl 12) or ((bytes[i + 1].toInt() and 0x3F) shl 6) or (bytes[i + 2].toInt() and 0x3F)).toChar())
                        i += 3
                    }
                }
            }
            return result.toString()
        }
    }
}
