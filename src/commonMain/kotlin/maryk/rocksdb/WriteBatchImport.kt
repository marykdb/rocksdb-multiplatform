package maryk.rocksdb

/**
 * Validates serialized records and rebuilds an owned batch for this database.
 * The import accepts puts, merges, deletes, single deletes, range deletes, and
 * log data. It rejects transaction markers and engine-internal record types.
 *
 * A source family ID of zero selects this database's default family. Supply
 * [columnFamilies] for every nonzero source family ID to map it to an open
 * handle belonging to this database. Every referenced handle must stay open
 * through import and write. The original sequence header is discarded.
 *
 * Import does not write to the database. The usual write preconditions apply,
 * including the history requirements of single deletes and the configured
 * merge operators. Call [RocksDB.write] on this database to apply the result.
 * Import into a pessimistic [TransactionDB] rejects single-delete records.
 *
 * @throws IllegalArgumentException if the encoding is malformed, a record is
 * unsupported, or a family mapping is invalid.
 * @throws IllegalStateException if the database or a target handle is closed.
 */
fun RocksDB.importWriteBatch(
    serialized: ByteArray,
    columnFamilies: Map<Int, ColumnFamilyHandle> = emptyMap(),
): WriteBatch {
    val families = columnFamilies.toMap()
    require(0 !in families) { "Source family ID zero always selects the default column family." }
    val bytes = serialized.copyOf()
    for (family in serializedWriteBatchFamilyIds(bytes)) {
        require(family in families) { "Missing mapping for source family ID ${family.toUInt()}." }
    }
    return withBatchImportHandles(families.values) { rebuildValidatedWriteBatch(bytes, families) }
}

/** Validates the records and returns only the named column-family IDs they reference. */
internal fun serializedWriteBatchFamilyIds(bytes: ByteArray): Set<Int> = buildSet {
    SerializedBatchReader(bytes).visit { _, familyId, _, _ ->
        if (familyId != 0) add(familyId)
    }
}

internal fun RocksDB.rebuildValidatedWriteBatch(
    bytes: ByteArray,
    families: Map<Int, ColumnFamilyHandle>,
): WriteBatch {
    val batch = WriteBatch()
    return try {
        SerializedBatchReader(bytes).visit { kind, familyId, keyRange, valueRange ->
            val target = if (familyId == 0) null else families.getValue(familyId)
            val key = bytes.copyOfRange(keyRange.first, keyRange.last + 1)
            val value = valueRange?.let { bytes.copyOfRange(it.first, it.last + 1) }
            when (kind) {
                BatchRecord.PUT -> {
                    val payload = checkNotNull(value)
                    if (target == null) batch.put(key, payload) else batch.put(target, key, payload)
                }
                BatchRecord.MERGE -> {
                    val payload = checkNotNull(value)
                    if (target == null) batch.merge(key, payload) else batch.merge(target, key, payload)
                }
                BatchRecord.DELETE -> if (target == null) batch.delete(key) else batch.delete(target, key)
                BatchRecord.SINGLE_DELETE -> if (target == null) batch.singleDelete(key) else batch.singleDelete(target, key)
                BatchRecord.DELETE_RANGE -> {
                    val end = checkNotNull(value)
                    if (target == null) batch.deleteRange(key, end) else batch.deleteRange(target, key, end)
                }
                BatchRecord.LOG_DATA -> batch.putLogData(key)
            }
        }
        requireBatchWriteSupported(batch)
        batch
    } catch (failure: Throwable) {
        batch.close()
        throw failure
    }
}

internal expect fun <T> RocksDB.withBatchImportHandles(
    columnFamilies: Collection<ColumnFamilyHandle>,
    block: () -> T,
): T

// The accepted record IDs come from RocksDB's ValueType in db/dbformat.h.
private enum class BatchRecord(val hasValue: Boolean) {
    PUT(true), MERGE(true), DELETE(false), SINGLE_DELETE(false), DELETE_RANGE(true), LOG_DATA(false),
}

private const val SEQUENCE_HEADER_BYTES = 8
private const val BATCH_HEADER_BYTES = 12

private class SerializedBatchReader(private val bytes: ByteArray) {
    private var offset = BATCH_HEADER_BYTES

    fun visit(record: (BatchRecord, Int, IntRange, IntRange?) -> Unit) {
        require(bytes.size >= BATCH_HEADER_BYTES) { "A serialized write batch needs its 12-byte header." }
        var expectedCount = 0u
        for (index in SEQUENCE_HEADER_BYTES until BATCH_HEADER_BYTES) {
            expectedCount = expectedCount or (bytes[index].toUByte().toUInt() shl ((index - SEQUENCE_HEADER_BYTES) * 8))
        }
        var count = 0u
        while (offset < bytes.size) {
            val tag = bytes[offset++].toUByte().toInt()
            val kind = when (tag) {
                0x00, 0x04 -> BatchRecord.DELETE
                0x01, 0x05 -> BatchRecord.PUT
                0x02, 0x06 -> BatchRecord.MERGE
                0x03 -> BatchRecord.LOG_DATA
                0x07, 0x08 -> BatchRecord.SINGLE_DELETE
                0x0e, 0x0f -> BatchRecord.DELETE_RANGE
                else -> throw IllegalArgumentException("Unsupported write-batch tag $tag at byte ${offset - 1}.")
            }
            val family = when (tag) {
                0x04, 0x05, 0x06, 0x08, 0x0e -> readVarint().toInt()
                else -> 0
            }
            val key = readPayload()
            val value = if (kind.hasValue) readPayload() else null
            if (kind != BatchRecord.LOG_DATA) count++
            record(kind, family, key, value)
        }
        require(count == expectedCount) { "Write-batch count is $expectedCount, but $count write records were encoded." }
    }

    private fun readPayload(): IntRange {
        val size = readVarint()
        require(size <= (bytes.size - offset).toUInt()) { "Truncated write-batch payload at byte $offset." }
        val start = offset
        offset += size.toInt()
        return start until offset
    }

    private fun readVarint(): UInt {
        var value = 0u
        for (shift in 0..28 step 7) {
            require(offset < bytes.size) { "Truncated write-batch varint at byte $offset." }
            val byte = bytes[offset++].toUByte().toUInt()
            require(shift != 28 || byte <= 0x0fu) { "Write-batch varint overflows at byte ${offset - 1}." }
            value = value or ((byte and 0x7fu) shl shift)
            if (byte < 0x80u) return value
        }
        error("Unreachable write-batch varint state.")
    }
}
