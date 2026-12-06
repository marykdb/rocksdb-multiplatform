package maryk.rocksdb

/**
 * Encodes an application batch with the binary names of its referenced column families.
 *
 * Supply the open [columnFamilies] from the database used to build [batch].
 * The envelope includes only the named families referenced by the batch. The
 * default family is implicit. Keep the database, batch, and handles open and
 * avoid editing the batch while exporting it.
 *
 * The versioned envelope includes a CRC-32 checksum over its header, family
 * table, and payload. The supported records match [RocksDB.importWriteBatch].
 */
fun RocksDB.exportPortableWriteBatch(
    batch: WriteBatch,
    columnFamilies: Collection<ColumnFamilyHandle> = emptyList(),
): ByteArray {
    check(batch.isOwningHandle()) { "Write batch is closed or borrowed." }
    val payload = batch.data()
    val referencedIds = serializedWriteBatchFamilyIds(payload)
    val handles = columnFamilies.toList()
    return withBatchImportHandles(handles) {
        val names = mutableMapOf<Int, BatchFamilyName>()
        for (handle in handles) {
            val id = handle.getID()
            if (id in referencedIds) {
                val name = BatchFamilyName(handle.getName())
                val previous = names.put(id, name)
                require(previous == null || previous == name) { "Conflicting names for source family ID ${id.toUInt()}." }
            }
        }
        require(names.keys == referencedIds) { "An open source handle is required for every named family in the batch." }
        require(names.values.toSet().size == names.size) { "The batch references distinct families with the same name." }
        encodePortableWriteBatch(payload, names)
    }
}

/**
 * Validates an envelope and rebuilds an owned write batch for this database.
 *
 * Pass the destination's open, active [columnFamilies], such as the handles
 * returned when opening the database. Named families are matched by binary
 * name and may have different IDs. Default-family records go to the
 * destination's default family. A missing or ambiguous name fails the import.
 *
 * Keep the database and selected handles open through import and write. Keep
 * the referenced schema stable for that interval. Remove dropped family handles
 * from the replay set, even if a new family has the same name. This operation does not
 * write data or create families. Apply the result through [RocksDB.write].
 * Import discards the original sequence number and preserves the record order.
 * Import into a pessimistic [TransactionDB] rejects single-delete records.
 */
fun RocksDB.importPortableWriteBatch(
    envelope: ByteArray,
    columnFamilies: Collection<ColumnFamilyHandle> = emptyList(),
): WriteBatch = withPortableBatchFamilies(envelope, columnFamilies) { payload, families ->
    rebuildValidatedWriteBatch(payload, families)
}

/**
 * Resolves the envelope's families and applies the reconstructed batch in one write.
 * The handle and schema requirements of [importPortableWriteBatch] apply.
 * For named-family batches, [WriteOptions.ignoreMissingColumnFamilies] must be false.
 * [TransactionDB] rejects envelopes containing single deletes before any records are applied.
 * Pessimistic transactions on the pinned engine do not reliably lock batched single deletes.
 */
fun RocksDB.replayPortableWriteBatch(
    envelope: ByteArray,
    writeOptions: WriteOptions,
    columnFamilies: Collection<ColumnFamilyHandle> = emptyList(),
) {
    check(writeOptions.isOwningHandle()) { "Write options are closed or borrowed." }
    withPortableBatchFamilies(envelope, columnFamilies) { payload, families ->
        require(families.isEmpty() || !writeOptions.ignoreMissingColumnFamilies()) {
            "Portable replay requires missing column families to be reported as errors."
        }
        rebuildValidatedWriteBatch(payload, families).use { write(writeOptions, it) }
    }
}

private fun <T> RocksDB.withPortableBatchFamilies(
    envelope: ByteArray,
    columnFamilies: Collection<ColumnFamilyHandle>,
    block: (ByteArray, Map<Int, ColumnFamilyHandle>) -> T,
): T {
    val decoded = decodePortableWriteBatch(envelope.copyOf())
    val handles = columnFamilies.toList()
    return withBatchImportHandles(handles) {
        val requiredNames = decoded.names.values.toSet()
        val byName = mutableMapOf<BatchFamilyName, ColumnFamilyHandle>()
        if (requiredNames.isNotEmpty()) {
            for (handle in handles) {
                // Source ID zero is the only way to address the default family.
                if (handle.getID() == 0) continue
                val name = BatchFamilyName(handle.getName())
                if (name in requiredNames) {
                    val previous = byName.put(name, handle)
                    require(previous == null || previous.getID() == handle.getID()) {
                        "Multiple destination column families match a name in the envelope."
                    }
                }
            }
        }
        val families = decoded.names.mapValues { (id, name) ->
            requireNotNull(byName[name]) { "No open destination column family matches source family ID ${id.toUInt()}." }
        }
        block(decoded.payload, families)
    }
}

private class BatchFamilyName(val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean = other is BatchFamilyName && bytes.contentEquals(other.bytes)
    override fun hashCode(): Int = bytes.contentHashCode()
}

private class DecodedPortableBatch(val payload: ByteArray, val names: Map<Int, BatchFamilyName>)

private val portableBatchMagic = byteArrayOf(0x52, 0x57, 0x42, 0x45) // RWBE
private const val PORTABLE_BATCH_VERSION = 1

// Version 1 uses little-endian 32-bit integers. Magic, version, family count,
// (source ID, name length, name bytes)*, payload length, payload, CRC-32.
private fun encodePortableWriteBatch(payload: ByteArray, names: Map<Int, BatchFamilyName>): ByteArray {
    val intSize = Int.SIZE_BYTES
    val size = portableBatchMagic.size.toLong() + 4L * intSize + payload.size +
        names.values.sumOf { 2L * intSize + it.bytes.size }
    require(size <= Int.MAX_VALUE) { "The portable write batch is too large." }

    val envelope = ByteArray(size.toInt())
    portableBatchMagic.copyInto(envelope)
    var offset = portableBatchMagic.size
    fun writeInt(value: Int) {
        envelope.putLittleEndianInt(offset, value)
        offset += intSize
    }

    writeInt(PORTABLE_BATCH_VERSION)
    writeInt(names.size)
    for (id in names.keys.sortedBy { it.toUInt() }) {
        val name = names.getValue(id).bytes
        writeInt(id)
        writeInt(name.size)
        name.copyInto(envelope, offset)
        offset += name.size
    }
    writeInt(payload.size)
    payload.copyInto(envelope, offset)
    offset += payload.size
    writeInt(envelope.portableBatchChecksum(offset))
    return envelope
}

private fun decodePortableWriteBatch(envelope: ByteArray): DecodedPortableBatch {
    val intSize = Int.SIZE_BYTES
    require(envelope.size >= portableBatchMagic.size + 4 * intSize) { "Truncated portable write-batch header." }
    require(portableBatchMagic.indices.all { envelope[it] == portableBatchMagic[it] }) {
        "Invalid portable write-batch magic."
    }

    val checksumOffset = envelope.size - intSize
    require(envelope.portableBatchChecksum(checksumOffset) == envelope.littleEndianInt(checksumOffset)) {
        "Portable write-batch checksum mismatch."
    }

    val reader = PortableBatchReader(envelope, checksumOffset)
    val version = reader.readInt()
    require(version == PORTABLE_BATCH_VERSION) { "Unsupported portable write-batch version ${version.toUInt()}." }
    val familyCount = reader.readInt()
    require(familyCount in 0..(reader.remaining - intSize) / (2 * intSize)) {
        "Invalid portable write-batch family count."
    }

    val names = mutableMapOf<Int, BatchFamilyName>()
    val uniqueNames = mutableSetOf<BatchFamilyName>()
    repeat(familyCount) {
        val id = reader.readInt()
        require(id != 0 && id !in names) { "Invalid or duplicate source family ID ${id.toUInt()}." }
        val name = BatchFamilyName(reader.readBytes(reader.readInt()))
        require(uniqueNames.add(name)) { "Duplicate column-family name in the envelope." }
        names[id] = name
    }

    val payloadLength = reader.readInt()
    require(payloadLength == reader.remaining) { "Invalid portable write-batch payload length." }
    val payload = reader.readBytes(payloadLength)
    require(serializedWriteBatchFamilyIds(payload) == names.keys) {
        "The portable write-batch family table does not match the payload."
    }
    return DecodedPortableBatch(payload, names)
}

private class PortableBatchReader(private val bytes: ByteArray, private val end: Int) {
    private var offset = portableBatchMagic.size
    val remaining: Int get() = end - offset

    fun readInt(): Int {
        require(remaining >= Int.SIZE_BYTES) { "Truncated portable write-batch integer." }
        val value = bytes.littleEndianInt(offset)
        offset += Int.SIZE_BYTES
        return value
    }

    fun readBytes(size: Int): ByteArray {
        require(size in 0..remaining) { "Truncated or invalid portable write-batch field." }
        val start = offset
        offset += size
        return bytes.copyOfRange(start, offset)
    }
}

private fun ByteArray.putLittleEndianInt(offset: Int, value: Int) {
    for (i in 0 until Int.SIZE_BYTES) this[offset + i] = (value ushr (8 * i)).toByte()
}

private fun ByteArray.littleEndianInt(offset: Int): Int {
    var value = 0
    for (i in 0 until Int.SIZE_BYTES) value = value or ((this[offset + i].toInt() and 0xff) shl (8 * i))
    return value
}

// IEEE CRC-32 (the ZIP polynomial), with all bits set initially and at final XOR.
private val crc32Table = IntArray(256) { initial ->
    var value = initial
    repeat(8) {
        val lowBit = value and 1
        value = (value ushr 1) xor if (lowBit == 0) 0 else 0xedb88320.toInt()
    }
    value
}

private fun ByteArray.portableBatchChecksum(end: Int): Int {
    var crc = -1
    for (i in 0 until end) crc = (crc ushr 8) xor crc32Table[(crc xor this[i].toInt()) and 0xff]
    return crc.inv()
}
