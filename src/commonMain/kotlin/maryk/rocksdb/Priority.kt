package maryk.rocksdb

/**
 * The thread pool priority. Use [BOTTOM], [LOW], or [HIGH] when an [Env]
 * operation addresses a specific pool. [TOTAL] is the enum sentinel.
 */
expect enum class Priority {
    BOTTOM,
    LOW,
    HIGH,
    TOTAL;
}
