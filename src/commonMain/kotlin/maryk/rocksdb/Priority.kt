package maryk.rocksdb

/**
 * The thread pool priority. Use [BOTTOM], [LOW], [HIGH], or [READ] when an [Env]
 * operation addresses a specific pool. [TOTAL] is the enum sentinel.
 */
expect enum class Priority {
    BOTTOM,
    LOW,
    HIGH,
    READ,
    TOTAL;
}
