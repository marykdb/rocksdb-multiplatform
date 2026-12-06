package maryk.rocksdb

import cnames.structs.rocksdb_env_t
import kotlinx.cinterop.CPointer
import rocksdb.rocksdb_create_default_env

actual abstract class Env
protected constructor(internal val native: CPointer<rocksdb_env_t>?)
    : RocksObject() {
    internal open fun hasHostFileSystem(): Boolean = false

    actual fun getBackgroundThreads(priority: Priority): Int {
        checkOwningHandle()
        return rocksdb.rocksdb_env_get_background_threads_with_priority(native, priority.backgroundPoolValue())
    }

    actual fun setBackgroundThreads(number: Int, priority: Priority): Env {
        checkOwningHandle()
        rocksdb.rocksdb_env_set_background_threads_with_priority(native, number, priority.backgroundPoolValue())
        return this
    }

    actual fun setBackgroundThreads(number: Int): Env = setBackgroundThreads(number, Priority.LOW)

    actual fun getThreadPoolQueueLen(priority: Priority): Int {
        checkOwningHandle()
        return rocksdb.rocksdb_env_get_thread_pool_queue_length_with_priority(native, priority.backgroundPoolValue())
    }

    actual fun incBackgroundThreadsIfNeeded(number: Int, priority: Priority): Env {
        checkOwningHandle()
        rocksdb.rocksdb_env_inc_background_threads_if_needed(native, number, priority.backgroundPoolValue())
        return this
    }

    actual fun lowerThreadPoolIOPriority(priority: Priority): Env {
        checkOwningHandle()
        rocksdb.rocksdb_env_lower_with_priority_thread_pool_io_priority(native, priority.backgroundPoolValue())
        return this
    }

    actual fun lowerThreadPoolCPUPriority(priority: Priority): Env {
        checkOwningHandle()
        rocksdb.rocksdb_env_lower_with_priority_thread_pool_cpu_priority(native, priority.backgroundPoolValue())
        return this
    }

    override fun close() {
        if (tryClose()) {
            rocksdb.rocksdb_env_destroy(native)
        }
        super.close()
    }
}

private fun Priority.backgroundPoolValue(): Int = when (this) {
    Priority.BOTTOM, Priority.LOW, Priority.HIGH, Priority.READ -> value.toInt()
    Priority.USER, Priority.TOTAL -> throw IllegalArgumentException("$this is not a background thread pool")
}

private val defaultEnvironment: Env by lazy {
    RocksEnv(requireNotNull(rocksdb_create_default_env()) {
        "Unable to allocate RocksDB default environment"
    })
}

actual fun getDefaultEnv(): Env = defaultEnvironment
