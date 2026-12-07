package maryk.rocksdb

import maryk.rocksdb.OptionValueType.BOOLEAN
import maryk.rocksdb.OptionValueType.DOUBLE
import maryk.rocksdb.OptionValueType.INT
import maryk.rocksdb.OptionValueType.INT_ARRAY
import maryk.rocksdb.OptionValueType.LONG
import maryk.rocksdb.OptionValueType.STRING

/**
 * Independent snapshot of the portable scalar DB options currently in effect.
 * Keys use RocksDB's option-string names. This is a supported subset, not every
 * DB option. Later updates do not change this map. Apply changes with a fresh
 * [mutableDBOptionsBuilder], rather than replacing all options from a snapshot.
 */
expect fun RocksDB.effectiveDBOptions(): Map<String, String>

/**
 * Independent snapshot of the portable scalar mutable options for the supplied
 * column family, or the default family when null. Enum and structured settings
 * are omitted because RocksJava cannot safely round-trip all of them. TTL and
 * periodic-compaction engine-default sentinel values are represented as "-2".
 */
expect fun RocksDB.effectiveColumnFamilyOptions(
    columnFamilyHandle: ColumnFamilyHandle? = null,
): Map<String, String>

/** Value shapes used by the portable effective-option snapshots. */
internal enum class OptionValueType { BOOLEAN, INT, LONG, DOUBLE, STRING, INT_ARRAY }

/** Returns the option names and value shapes supported by [RocksDB.effectiveDBOptions]. */
internal fun effectiveDBOptionTypes(): Map<String, OptionValueType> = dbOptionTypes.toMap()

/** Returns the option names and value shapes supported by [RocksDB.effectiveColumnFamilyOptions]. */
internal fun effectiveColumnFamilyOptionTypes(): Map<String, OptionValueType> = columnFamilyOptionTypes.toMap()

private val dbOptionTypes = mapOf(
    "max_background_jobs" to INT,
    "max_background_compactions" to INT,
    "max_compaction_trigger_wakeup_seconds" to LONG,
    "avoid_flush_during_shutdown" to BOOLEAN,
    "writable_file_max_buffer_size" to LONG,
    "delayed_write_rate" to LONG,
    "max_total_wal_size" to LONG,
    "delete_obsolete_files_period_micros" to LONG,
    "stats_dump_period_sec" to INT,
    "stats_persist_period_sec" to INT,
    "stats_history_buffer_size" to LONG,
    "max_open_files" to INT,
    "bytes_per_sync" to LONG,
    "wal_bytes_per_sync" to LONG,
    "strict_bytes_per_sync" to BOOLEAN,
    "compaction_readahead_size" to LONG,
    "daily_offpeak_time_utc" to STRING,
)

private val columnFamilyOptionTypes = mapOf(
    "write_buffer_size" to LONG,
    "max_write_buffer_number" to INT,
    "arena_block_size" to LONG,
    "memtable_prefix_bloom_size_ratio" to DOUBLE,
    "memtable_whole_key_filtering" to BOOLEAN,
    "memtable_huge_page_size" to LONG,
    "max_successive_merges" to LONG,
    "inplace_update_num_locks" to LONG,
    "disable_auto_compactions" to BOOLEAN,
    "soft_pending_compaction_bytes_limit" to LONG,
    "hard_pending_compaction_bytes_limit" to LONG,
    "level0_file_num_compaction_trigger" to INT,
    "level0_slowdown_writes_trigger" to INT,
    "level0_stop_writes_trigger" to INT,
    "max_compaction_bytes" to LONG,
    "target_file_size_base" to LONG,
    "target_file_size_multiplier" to INT,
    "max_bytes_for_level_base" to LONG,
    "max_bytes_for_level_multiplier" to DOUBLE,
    "max_bytes_for_level_multiplier_additional" to INT_ARRAY,
    "ttl" to LONG,
    "periodic_compaction_seconds" to LONG,
    "max_sequential_skip_in_iterations" to LONG,
    "report_bg_io_stats" to BOOLEAN,
    "paranoid_file_checks" to BOOLEAN,
    "experimental_mempurge_threshold" to DOUBLE,
    "min_tombstones_for_range_conversion" to INT,
    "read_triggered_compaction_threshold" to DOUBLE,
    "enable_blob_files" to BOOLEAN,
    "min_blob_size" to LONG,
    "blob_file_size" to LONG,
    "enable_blob_garbage_collection" to BOOLEAN,
    "blob_garbage_collection_age_cutoff" to DOUBLE,
    "blob_garbage_collection_force_threshold" to DOUBLE,
    "blob_compaction_readahead_size" to LONG,
    "blob_file_starting_level" to INT,
)

internal val effectiveDBOptionKeys = dbOptionTypes.keys
internal val effectiveColumnFamilyOptionKeys = columnFamilyOptionTypes.keys

/** Skip nested/escaped values while selecting only known flat options from native serialization. */
internal fun effectiveOptionSnapshot(source: String, keys: Set<String>): Map<String, String> {
    val result = linkedMapOf<String, String>()
    var start = 0
    var depth = 0
    var escaped = false
    fun add(end: Int) {
        val entry = source.substring(start, end)
        val equals = entry.indexOf('=')
        if (equals < 0) return
        val key = entry.substring(0, equals).trim()
        if (key in keys) {
            val value = entry.substring(equals + 1).trim()
            result[key] = normalizeCompactionAgeOptionValue(key, value)
        }
    }
    source.forEachIndexed { index, c ->
        when {
            escaped -> escaped = false
            c == '\\' -> escaped = true
            c == '{' -> depth++
            c == '}' -> depth--
            c == ';' && depth == 0 -> {
                add(index)
                start = index + 1
            }
        }
    }
    add(source.length)
    return result.toMap()
}
