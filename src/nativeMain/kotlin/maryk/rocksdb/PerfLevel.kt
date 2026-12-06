package maryk.rocksdb

import rocksdb.rocksdb_disable
import rocksdb.rocksdb_enable_count
import rocksdb.rocksdb_enable_time
import rocksdb.rocksdb_enable_time_and_cpu_time_except_for_mutex
import rocksdb.rocksdb_enable_time_except_for_mutex
import rocksdb.rocksdb_out_of_bounds
import rocksdb.rocksdb_uninitialized

actual enum class PerfLevel(internal val value: Byte, internal val nativeValue: Int) {
    UNINITIALIZED(0, rocksdb_uninitialized.toInt()),
    DISABLE(1, rocksdb_disable.toInt()),
    ENABLE_COUNT(2, rocksdb_enable_count.toInt()),
    ENABLE_TIME_EXCEPT_FOR_MUTEX(3, rocksdb_enable_time_except_for_mutex.toInt()),
    ENABLE_TIME_AND_CPU_TIME_EXCEPT_FOR_MUTEX(4, rocksdb_enable_time_and_cpu_time_except_for_mutex.toInt()),
    ENABLE_TIME(5, rocksdb_enable_time.toInt()),
    OUT_OF_BOUNDS(6, rocksdb_out_of_bounds.toInt());

    actual fun getValue(): Byte = value
}

actual fun perfLevelFromValue(value: Byte): PerfLevel =
    PerfLevel.values().firstOrNull { it.value == value }
        ?: throw IllegalArgumentException("Unknown PerfLevel constant $value")

internal fun perfLevelFromNativeValue(value: Int): PerfLevel =
    PerfLevel.entries.firstOrNull { it.nativeValue == value }
        ?: throw IllegalArgumentException("Unknown native PerfLevel constant $value")
