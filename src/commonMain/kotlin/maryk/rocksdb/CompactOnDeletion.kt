package maryk.rocksdb

/**
 * Adds RocksDB's built-in collector without replacing previously configured collectors.
 *
 * The collector can mark an SST for compaction when at least [deletionTrigger]
 * deletions occur in a sliding window of [windowSize] entries (rounded up to a
 * multiple of 128), or when the file's deletion ratio reaches [deletionRatio].
 * A window size of zero enables ratio-only tracking. A ratio of zero disables
 * the ratio check. Automatic compactions must be enabled for RocksDB to act on
 * the mark.
 */
expect fun Options.addCompactOnDeletionCollector(
    windowSize: Int,
    deletionTrigger: Int,
    deletionRatio: Double = 0.0,
): Options

internal fun validateCompactOnDeletionCollector(windowSize: Int, deletionTrigger: Int, deletionRatio: Double) {
    require(windowSize >= 0) { "windowSize must be non-negative" }
    require(deletionTrigger >= 0) { "deletionTrigger must be non-negative" }
    require(windowSize == 0 || deletionTrigger > 0) { "A sliding window requires a positive deletionTrigger" }
    require(deletionRatio in 0.0..1.0) { "deletionRatio must be between 0 and 1" }
    require(windowSize > 0 || deletionRatio > 0) { "Set a sliding window or a positive deletionRatio" }
}
