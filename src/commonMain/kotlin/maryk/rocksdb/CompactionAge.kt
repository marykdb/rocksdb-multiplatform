package maryk.rocksdb

/**
 * Request RocksDB's startup default for TTL or periodic-compaction age in seconds.
 * The sentinel is -2, rather than a duration. Zero disables the corresponding age trigger.
 * Live updates retain this raw marker in 11.8.1; use a concrete duration for live policy changes.
 */
const val engineDefaultCompactionAgeSeconds: Long = -2L

internal fun normalizeCompactionAgeOptionValue(name: String, value: String): String =
    if ((name == "ttl" || name == "periodic_compaction_seconds") && value == "18446744073709551614") {
        engineDefaultCompactionAgeSeconds.toString()
    } else value
