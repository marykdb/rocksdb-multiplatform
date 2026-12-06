package maryk.rocksdb

actual fun createSstFileManager(
    env: Env,
    deleteRateBytesPerSecond: Long,
    maxTrashDbRatio: Double,
    maxDeleteChunkBytes: Long,
): SstFileManager {
    validateSstFileManagerOptions(deleteRateBytesPerSecond, maxTrashDbRatio, maxDeleteChunkBytes)
    return SstFileManager(env, null, deleteRateBytesPerSecond, maxTrashDbRatio, maxDeleteChunkBytes)
}
