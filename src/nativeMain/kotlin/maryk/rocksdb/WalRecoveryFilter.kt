@file:OptIn(kotlinx.cinterop.UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_walfilter_t
import cnames.structs.rocksdb_writebatch_t
import kotlinx.cinterop.*
import maryk.sizeTToInt
import maryk.toByteArray
import maryk.toCheckedLong
import platform.posix.size_t
import platform.posix.size_tVar
import kotlin.native.concurrent.ThreadLocal
import rocksdb.rocksdb_options_set_wal_filter
import rocksdb.rocksdb_wal_filter_continue_processing
import rocksdb.rocksdb_wal_filter_corrupted_record
import rocksdb.rocksdb_wal_filter_ignore_current_record
import rocksdb.rocksdb_wal_filter_stop_replay
import rocksdb.rocksdb_walfilter_create
import rocksdb.rocksdb_walfilter_destroy

actual class WalRecoveryFilter internal constructor(
    private val native: CPointer<rocksdb_walfilter_t>,
) : RocksObject(), AutoCloseable {
    internal fun openHandle(): CPointer<rocksdb_walfilter_t> {
        checkOwningHandle()
        return native
    }

    actual override fun close() {
        if (tryClose()) rocksdb_walfilter_destroy(native)
    }
}

private class WalCallbacks(
    val name: CPointer<ByteVar>,
    val onColumnFamilies: (Map<Int, Long>, Map<String, Int>) -> Unit,
    val onRecord: (WalRecoveryRecord, WalRecoveryBatch) -> WalRecoveryAction,
)

// RocksDB reports the column families and replays the WAL on the opening thread.
@ThreadLocal
private var failedColumnFamilyCallback: COpaquePointer? = null

actual fun createWalRecoveryFilter(
    onColumnFamilies: (Map<Int, Long>, Map<String, Int>) -> Unit,
    onRecord: (WalRecoveryRecord, WalRecoveryBatch) -> WalRecoveryAction,
): WalRecoveryFilter {
    val name = nativeHeap.allocArrayOf((WAL_RECOVERY_FILTER_NAME + '\u0000').encodeToByteArray())
    try {
        val state = StableRef.create(WalCallbacks(name, onColumnFamilies, onRecord))
        try {
            return WalRecoveryFilter(requireNotNull(rocksdb_walfilter_create(
                state.asCPointer(), staticCFunction(::destroyWalCallbacks), staticCFunction(::onWalColumnFamilies),
                staticCFunction(::onWalRecord), staticCFunction(::walFilterName),
            )) { "Unable to allocate WAL recovery filter" })
        } catch (failure: Throwable) {
            state.dispose()
            throw failure
        }
    } catch (failure: Throwable) {
        nativeHeap.free(name.rawValue)
        throw failure
    }
}

private fun destroyWalCallbacks(state: COpaquePointer?) {
    val reference = state?.asStableRef<WalCallbacks>() ?: return
    if (failedColumnFamilyCallback == state) failedColumnFamilyCallback = null
    nativeHeap.free(reference.get().name.rawValue)
    reference.dispose()
}

private fun walFilterName(state: COpaquePointer?): CPointer<ByteVar>? = state?.asStableRef<WalCallbacks>()?.get()?.name

private fun onWalColumnFamilies(
    state: COpaquePointer?,
    familyIds: CPointer<UIntVar>?,
    logNumbers: CPointer<ULongVar>?,
    logCount: size_t,
    names: CPointer<CPointerVar<ByteVar>>?,
    nameLengths: CPointer<size_tVar>?,
    nameIds: CPointer<UIntVar>?,
    nameCount: size_t,
) {
    val callbacks = state?.asStableRef<WalCallbacks>()?.get() ?: return
    try {
        val logsById = buildMap {
            repeat(sizeTToInt(logCount, "WAL file number count")) { index ->
                put(familyIds!![index].toInt(), logNumbers!![index].toCheckedLong("WAL file number"))
            }
        }
        val idsByName = buildMap {
            repeat(sizeTToInt(nameCount, "WAL column family count")) { index ->
                val name = requireNotNull(names!![index]).toByteArray(nameLengths!![index])
                    .decodeToString(throwOnInvalidSequence = true)
                require(name.none { it == '\u0000' || it.code in 0xD800..0xDFFF }) {
                    "WAL recovery filters require NUL-free column-family names in the Basic Multilingual Plane."
                }
                put(name, nameIds!![index].toInt())
            }
        }
        checkWalRecoveryFamilyMap(logsById, idsByName)
        callbacks.onColumnFamilies(logsById, idsByName)
        if (failedColumnFamilyCallback == state) failedColumnFamilyCallback = null
    } catch (_: Throwable) {
        failedColumnFamilyCallback = state
    }
}

private fun onWalRecord(
    state: COpaquePointer?,
    logNumber: ULong,
    logFileName: CPointer<ByteVar>?,
    logFileNameLength: size_t,
    batch: CPointer<rocksdb_writebatch_t>?,
    newBatch: CPointer<rocksdb_writebatch_t>?,
    batchChanged: CPointer<UByteVar>?,
): Int {
    batchChanged?.pointed?.value = 0u
    if (state == null || state == failedColumnFamilyCallback) return rocksdb_wal_filter_corrupted_record.toInt()
    val action = try {
        val callbacks = state.asStableRef<WalCallbacks>().get()
        val record = WriteBatch(requireNotNull(batch), ownsNative = false).use {
            WalRecoveryRecord(
                logNumber.toCheckedLong("WAL file number"),
                requireNotNull(logFileName).toByteArray(logFileNameLength).decodeToString(),
                it.data(),
            )
        }
        WriteBatch(requireNotNull(newBatch), ownsNative = false).use {
            withWalRecoveryBatch(it) { replacement -> callbacks.onRecord(record, replacement) }
        }
    } catch (_: Throwable) {
        WalRecoveryAction.CORRUPTED
    }
    return when (action) {
        WalRecoveryAction.CONTINUE -> rocksdb_wal_filter_continue_processing
        WalRecoveryAction.REPLACE -> {
            batchChanged?.pointed?.value = 1u
            rocksdb_wal_filter_continue_processing
        }
        WalRecoveryAction.SKIP -> rocksdb_wal_filter_ignore_current_record
        WalRecoveryAction.STOP -> rocksdb_wal_filter_stop_replay
        WalRecoveryAction.CORRUPTED -> rocksdb_wal_filter_corrupted_record
    }.toInt()
}

actual fun Options.setWalRecoveryFilter(filter: WalRecoveryFilter): Options {
    checkOwningHandle()
    rocksdb_options_set_wal_filter(native, filter.openHandle())
    configuredWalRecoveryFilter = filter
    return this
}

actual fun DBOptions.setWalRecoveryFilter(filter: WalRecoveryFilter): DBOptions {
    checkOwningHandle()
    rocksdb_options_set_wal_filter(native, filter.openHandle())
    configuredWalRecoveryFilter = filter
    return this
}
