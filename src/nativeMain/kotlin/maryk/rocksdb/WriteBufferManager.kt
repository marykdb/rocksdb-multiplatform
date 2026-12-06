@file:OptIn(UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_write_buffer_manager_t
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UnsafeNumber
import maryk.asSizeT
import rocksdb.rocksdb_write_buffer_manager_create_with_cache
import rocksdb.rocksdb_write_buffer_manager_create_with_cache_and_policy
import rocksdb.rocksdb_write_buffer_manager_destroy
import rocksdb.rocksdb_write_buffer_manager_flush_policy
import rocksdb.rocksdb_write_buffer_manager_set_flush_policy

actual class WriteBufferManager internal constructor(
    internal val native: CPointer<rocksdb_write_buffer_manager_t>,
    private val allowStallFlag: Boolean,
) : RocksObject() {
    actual constructor(
        bufferSize: Long,
        cache: Cache,
        allowStall: Boolean,
    ) : this(createWriteBufferManager(bufferSize, cache, allowStall), allowStall)

    actual constructor(
        bufferSize: Long,
        cache: Cache,
    ) : this(bufferSize, cache, false)

    actual constructor(
        bufferSize: Long,
        cache: Cache,
        allowStall: Boolean,
        flushPolicy: WriteBufferManagerFlushPolicy,
    ) : this(createWriteBufferManager(bufferSize, cache, allowStall, flushPolicy), allowStall)

    actual fun allowStall(): Boolean = allowStallFlag

    actual fun flushPolicy(): WriteBufferManagerFlushPolicy {
        checkOwningHandle()
        val policy = rocksdb_write_buffer_manager_flush_policy(native)
        return WriteBufferManagerFlushPolicy.entries.getOrNull(policy)
            ?: error("Unknown RocksDB write buffer manager flush policy: $policy")
    }

    actual fun setFlushPolicy(flushPolicy: WriteBufferManagerFlushPolicy) {
        checkOwningHandle()
        rocksdb_write_buffer_manager_set_flush_policy(native, flushPolicy.ordinal)
    }

    override fun close() {
        if (tryClose()) {
            rocksdb_write_buffer_manager_destroy(native)
            super.close()
        }
    }
}

private fun createWriteBufferManager(
    bufferSize: Long,
    cache: Cache,
    allowStall: Boolean,
    flushPolicy: WriteBufferManagerFlushPolicy? = null,
): CPointer<rocksdb_write_buffer_manager_t> {
    cache.checkOwningHandle()
    val size = bufferSize.asSizeT()
    return requireNotNull(
        if (flushPolicy == null) {
            rocksdb_write_buffer_manager_create_with_cache(size, cache.native, allowStall)
        } else {
            rocksdb_write_buffer_manager_create_with_cache_and_policy(size, cache.native, allowStall, flushPolicy.ordinal)
        },
    ) { "Unable to allocate write buffer manager" }
}
