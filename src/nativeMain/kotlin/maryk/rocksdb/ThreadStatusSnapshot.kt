@file:OptIn(kotlinx.cinterop.UnsafeNumber::class)

package maryk.rocksdb

import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import maryk.asSizeT
import maryk.sizeTToInt
import maryk.toBoolean
import maryk.wrapWithNullErrorThrower
import rocksdb.rocksdb_env_get_thread_list
import rocksdb.rocksdb_slice_t
import rocksdb.rocksdb_thread_list_count
import rocksdb.rocksdb_thread_list_destroy
import rocksdb.rocksdb_thread_list_get
import rocksdb.rocksdb_thread_status_t

actual fun Env.threadStatus(): List<ThreadStatusSnapshot> {
    checkOwningHandle()
    val list = wrapWithNullErrorThrower { error -> rocksdb_env_get_thread_list(native, error) }
        ?: throw RocksDBException("Unable to read RocksDB thread status")
    try {
        return memScoped {
            val count = sizeTToInt(rocksdb_thread_list_count(list), "thread list size")
            val status = alloc<rocksdb_thread_status_t>()
            List(count) { index ->
                check(rocksdb_thread_list_get(list, index.asSizeT(), status.ptr).toBoolean()) {
                    "RocksDB thread snapshot index is out of bounds"
                }
                status.toSnapshot()
            }
        }
    } finally {
        rocksdb_thread_list_destroy(list)
    }
}

private fun rocksdb_thread_status_t.toSnapshot(): ThreadStatusSnapshot {
    val propertyCount = sizeTToInt(operation_property_count, "thread operation property count")
    val properties = checkNotNull(operation_properties)
    // The Native bundle uses the numeric values in rocksdb::ThreadStatus.
    return ThreadStatusSnapshot(
        threadId = thread_id.toLong(),
        threadType = ThreadStatusSnapshot.ThreadType.entries[thread_type],
        dbName = db_name.copyName(),
        columnFamilyName = cf_name.copyName(),
        operationType = ThreadStatusSnapshot.OperationType.entries[operation_type],
        operationElapsedMicros = operation_elapsed_micros.toLong(),
        operationStage = ThreadStatusSnapshot.OperationStage.entries[operation_stage],
        operationProperties = List(propertyCount) { properties[it].toLong() },
        stateType = ThreadStatusSnapshot.StateType.entries[state_type],
    )
}

private fun rocksdb_slice_t.copyName(): String? {
    val length = sizeTToInt(size, "thread status name length")
    return if (length == 0) null else checkNotNull(data).readBytes(length).decodeToString()
}
