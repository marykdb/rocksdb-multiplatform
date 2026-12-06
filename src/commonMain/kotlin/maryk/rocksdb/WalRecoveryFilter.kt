package maryk.rocksdb

/** An action to take on a write-ahead log record during recovery. */
enum class WalRecoveryAction {
    /** Replay the original batch. */
    CONTINUE,

    /** Replay the batch written into the callback's replacement. */
    REPLACE,

    /** Skip this record and continue replaying later records. */
    SKIP,

    /** Stop replay before this record. RocksDB discards the remaining records. */
    STOP,

    /** Treat the record as corrupt under the configured recovery policy. */
    CORRUPTED,
}

/** A copied write-ahead log record. Open [data] with [writeBatchFromData] to inspect its operations. */
class WalRecoveryRecord internal constructor(
    val logNumber: Long,
    val logFileName: String,
    val data: ByteArray,
)

/**
 * Builds a replacement in the default column family. Use only on the recovery callback thread
 * during the callback. RocksDB requires the replacement to contain at most as many operations
 * as the original batch.
 */
class WalRecoveryBatch internal constructor(private var batch: WriteBatch?) {
    fun put(key: ByteArray, value: ByteArray) = openBatch().put(key, value)
    fun merge(key: ByteArray, value: ByteArray) = openBatch().merge(key, value)
    fun delete(key: ByteArray) = openBatch().delete(key)
    fun singleDelete(key: ByteArray) = openBatch().singleDelete(key)
    fun deleteRange(beginKey: ByteArray, endKey: ByteArray) = openBatch().deleteRange(beginKey, endKey)
    fun putLogData(blob: ByteArray) = openBatch().putLogData(blob)

    private fun openBatch(): WriteBatch = checkNotNull(batch) { "WAL recovery batch is outside its callback" }

    internal fun invalidate() {
        batch = null
    }
}

/**
 * A caller-owned recovery filter. Close the options and databases that use it before closing it.
 * The callbacks may run during database open on different threads if the filter is shared.
 */
expect class WalRecoveryFilter : AutoCloseable {
    override fun close()
}

/**
 * Creates a filter with a copied column-family ID to log-number map and name to ID map.
 * The recovery name map requires NUL-free UTF-8 names in the Basic Multilingual Plane.
 * This is the subset that RocksJava's JNI callback preserves.
 * An exception in [onRecord] reports corruption for that record. An exception in
 * [onColumnFamilies] reports corruption on replay of records for that open.
 */
expect fun createWalRecoveryFilter(
    onColumnFamilies: (logNumbers: Map<Int, Long>, familyIds: Map<String, Int>) -> Unit = { _, _ -> },
    onRecord: (WalRecoveryRecord, WalRecoveryBatch) -> WalRecoveryAction,
): WalRecoveryFilter

/** Attach a caller-owned filter. Keep it open until these options and their databases close. */
expect fun Options.setWalRecoveryFilter(filter: WalRecoveryFilter): Options

/** Attach a caller-owned filter. Keep it open until these options and their databases close. */
expect fun DBOptions.setWalRecoveryFilter(filter: WalRecoveryFilter): DBOptions

internal const val WAL_RECOVERY_FILTER_NAME = "maryk.WalRecoveryFilter"

internal fun checkWalRecoveryFamilyNames(families: List<ColumnFamilyDescriptor>) {
    for (family in families) {
        val name = try {
            family.getName().decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("WAL recovery filters require UTF-8 column-family names.")
        }
        require(name.none { it == '\u0000' || it.code in 0xD800..0xDFFF }) {
            "WAL recovery filters require NUL-free column-family names in the Basic Multilingual Plane."
        }
    }
}

internal fun checkWalRecoveryFamilyMap(logNumbers: Map<Int, Long>, familyIds: Map<String, Int>) {
    require(familyIds.size == logNumbers.size && familyIds.values.toSet() == logNumbers.keys) {
        "WAL recovery column-family names could not be decoded without losing IDs."
    }
}

internal inline fun withWalRecoveryBatch(batch: WriteBatch, block: (WalRecoveryBatch) -> WalRecoveryAction): WalRecoveryAction {
    val replacement = WalRecoveryBatch(batch)
    return try {
        block(replacement)
    } finally {
        replacement.invalidate()
    }
}
