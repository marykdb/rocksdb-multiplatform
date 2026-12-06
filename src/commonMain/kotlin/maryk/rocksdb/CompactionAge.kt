package maryk.rocksdb

/**
 * Request RocksDB's startup default for TTL or periodic-compaction age in seconds.
 * The sentinel is -2, rather than a duration. Zero disables the corresponding age trigger.
 * RocksDB 11.14.0 retains the marker during live updates. Use a concrete duration for live policy changes.
 */
const val engineDefaultCompactionAgeSeconds: Long = -2L

internal fun normalizeCompactionAgeOptionValue(name: String, value: String): String =
    if ((name == "ttl" || name == "periodic_compaction_seconds") && value == "18446744073709551614") {
        engineDefaultCompactionAgeSeconds.toString()
    } else value
