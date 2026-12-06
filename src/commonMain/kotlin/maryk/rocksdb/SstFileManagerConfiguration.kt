package maryk.rocksdb

/**
 * Creates an SST file manager with explicit deletion settings.
 * Keep [env] open for the life of the manager and databases using it.
 * Use zero [deleteRateBytesPerSecond] to disable throttling and zero
 * [maxDeleteChunkBytes] to delete whole files in one operation.
 */
expect fun createSstFileManager(
    env: Env,
    deleteRateBytesPerSecond: Long,
    maxTrashDbRatio: Double,
    maxDeleteChunkBytes: Long,
): SstFileManager

internal fun validateSstFileManagerOptions(rate: Long, ratio: Double, chunk: Long) {
    require(rate >= 0) { "SST deletion rate must be nonnegative." }
    require(ratio.isFinite() && ratio >= 0.0) { "SST trash ratio must be finite and nonnegative." }
    require(chunk >= 0) { "SST deletion chunk size must be nonnegative." }
}
