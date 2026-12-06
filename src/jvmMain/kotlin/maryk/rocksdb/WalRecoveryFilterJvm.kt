package maryk.rocksdb

import org.rocksdb.AbstractWalFilter
import org.rocksdb.WalFilter.LogRecordFoundResult
import org.rocksdb.WalProcessingOption

actual class WalRecoveryFilter internal constructor(internal val bridge: AbstractWalFilter) : AutoCloseable {
    actual override fun close() = bridge.close()
}

actual fun createWalRecoveryFilter(
    onColumnFamilies: (Map<Int, Long>, Map<String, Int>) -> Unit,
    onRecord: (WalRecoveryRecord, WalRecoveryBatch) -> WalRecoveryAction,
): WalRecoveryFilter {
    loadRocksDBLibrary()
    return WalRecoveryFilter(WalRecoveryFilterBridge(onColumnFamilies, onRecord))
}

private class WalRecoveryFilterBridge(
    private val onColumnFamilies: (Map<Int, Long>, Map<String, Int>) -> Unit,
    private val onRecord: (WalRecoveryRecord, WalRecoveryBatch) -> WalRecoveryAction,
) : AbstractWalFilter() {
    private val mapFailed = ThreadLocal<Boolean>()

    // RocksJava calls this during construction of AbstractWalFilter.
    override fun name(): String = WAL_RECOVERY_FILTER_NAME

    override fun columnFamilyLogNumberMap(logNumbers: Map<Int, Long>, familyIds: Map<String, Int>) {
        try {
            checkWalRecoveryFamilyMap(logNumbers, familyIds)
            onColumnFamilies(logNumbers.toMap(), familyIds.toMap())
            mapFailed.remove()
        } catch (_: Throwable) {
            mapFailed.set(true)
        }
    }

    override fun logRecordFound(
        logNumber: Long,
        logFileName: String,
        batch: WriteBatch,
        newBatch: WriteBatch,
    ): LogRecordFoundResult {
        val action = try {
            if (mapFailed.get() == true) {
                WalRecoveryAction.CORRUPTED
            } else {
                val record = WalRecoveryRecord(logNumber, logFileName, batch.data())
                withWalRecoveryBatch(newBatch) { onRecord(record, it) }
            }
        } catch (_: Throwable) {
            WalRecoveryAction.CORRUPTED
        }
        val option = when (action) {
            WalRecoveryAction.CONTINUE, WalRecoveryAction.REPLACE -> WalProcessingOption.CONTINUE_PROCESSING
            WalRecoveryAction.SKIP -> WalProcessingOption.IGNORE_CURRENT_RECORD
            WalRecoveryAction.STOP -> WalProcessingOption.STOP_REPLAY
            WalRecoveryAction.CORRUPTED -> WalProcessingOption.CORRUPTED_RECORD
        }
        return LogRecordFoundResult(option, action == WalRecoveryAction.REPLACE)
    }
}

internal fun <T> T.validateOpenOptions(descriptors: List<ColumnFamilyDescriptor> = emptyList()): T
    where T : RocksObject, T : DBOptionsInterface<T> {
    check(isOwningHandle()) { "Options handle is closed." }
    (this as? Options)?.compactionFilter().checkConfiguredCompactionFilter()
    val filter = walFilter() as? WalRecoveryFilterBridge ?: return this
    check(filter.isOwningHandle()) { "WAL recovery filter is closed." }
    checkWalRecoveryFamilyNames(descriptors)
    return this
}

actual fun Options.setWalRecoveryFilter(filter: WalRecoveryFilter): Options {
    check(isOwningHandle()) { "Options handle is closed" }
    check(filter.bridge.isOwningHandle()) { "WAL recovery filter is closed" }
    return setWalFilter(filter.bridge)
}

actual fun DBOptions.setWalRecoveryFilter(filter: WalRecoveryFilter): DBOptions {
    check(isOwningHandle()) { "DBOptions handle is closed" }
    check(filter.bridge.isOwningHandle()) { "WAL recovery filter is closed" }
    return setWalFilter(filter.bridge)
}
