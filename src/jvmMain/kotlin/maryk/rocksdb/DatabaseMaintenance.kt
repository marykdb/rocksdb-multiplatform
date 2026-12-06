@file:Suppress("EXTENSION_SHADOWED_BY_MEMBER")
package maryk.rocksdb

actual typealias LogFile = org.rocksdb.LogFile

actual fun RocksDB.getSortedWalFiles(): List<LogFile> {
    checkBufferDatabaseHandles(null)
    return getSortedWalFiles()
}
actual fun RocksDB.approximateSizes(ranges: List<Range>, vararg sizeApproximationFlags: SizeApproximationFlag): LongArray =
    approximateSizes(null, ranges, *sizeApproximationFlags)
actual fun RocksDB.approximateSizes(columnFamilyHandle: ColumnFamilyHandle?, ranges: List<Range>, vararg sizeApproximationFlags: SizeApproximationFlag): LongArray {
    checkBufferDatabaseHandles(columnFamilyHandle)
    require(sizeApproximationFlags.any { it != SizeApproximationFlag.NONE }) { "Select at least one storage type for size estimation" }
    if (ranges.isEmpty()) return LongArray(0)
    return getApproximateSizes(columnFamilyHandle, ranges, *sizeApproximationFlags)
}
actual fun RocksDB.compactFiles(options: CompactionOptions, inputFileNames: List<String>, outputLevel: Int, outputPathId: Int): List<String> =
    compactFiles(options, null, inputFileNames, outputLevel, outputPathId)
actual fun RocksDB.compactFiles(options: CompactionOptions, columnFamilyHandle: ColumnFamilyHandle?, inputFileNames: List<String>, outputLevel: Int, outputPathId: Int): List<String> {
    checkFileCompactionInputs(options, columnFamilyHandle, inputFileNames)
    return compactFiles(options, columnFamilyHandle, inputFileNames, outputLevel, outputPathId, null)
}

actual fun RocksDB.compactFilesWithInfo(
    options: CompactionOptions, inputFileNames: List<String>, outputLevel: Int, outputPathId: Int,
): CompactFilesResult = compactFilesWithInfo(options, null, inputFileNames, outputLevel, outputPathId)

actual fun RocksDB.compactFilesWithInfo(
    options: CompactionOptions, columnFamilyHandle: ColumnFamilyHandle?,
    inputFileNames: List<String>, outputLevel: Int, outputPathId: Int,
): CompactFilesResult {
    checkFileCompactionInputs(options, columnFamilyHandle, inputFileNames)
    return org.rocksdb.CompactionJobInfo().use { info ->
        val outputs = compactFiles(options, columnFamilyHandle, inputFileNames, outputLevel, outputPathId, info)
        CompactFilesResult(outputs.toList(), CompactionJobInfo(info))
    }
}

private fun RocksDB.checkFileCompactionInputs(
    options: CompactionOptions,
    columnFamilyHandle: ColumnFamilyHandle?,
    inputFileNames: List<String>,
) {
    checkBufferDatabaseHandles(columnFamilyHandle)
    check(options.isOwningHandle()) { "Compaction options are closed." }
    require(inputFileNames.none { '\u0000' in it }) { "SST filename contains NUL" }
}

actual fun RocksDB.approximateMemTableStats(range: Range, columnFamilyHandle: ColumnFamilyHandle?): MemTableStats {
    checkBufferDatabaseHandles(columnFamilyHandle)
    return getApproximateMemTableStats(columnFamilyHandle, range).let { MemTableStats(it.count, it.size) }
}

actual fun RocksDB.tableProperties(columnFamilyHandle: ColumnFamilyHandle?): Map<String, TableProperties> {
    checkBufferDatabaseHandles(columnFamilyHandle)
    val properties = if (columnFamilyHandle == null) getPropertiesOfAllTables() else getPropertiesOfAllTables(columnFamilyHandle)
    return properties.mapValues { TableProperties(it.value) }
}

actual fun RocksDB.clipColumnFamily(columnFamilyHandle: ColumnFamilyHandle, begin: ByteArray, end: ByteArray) {
    checkBufferDatabaseHandles(columnFamilyHandle)
    clipColumnFamily(columnFamilyHandle, begin, end)
}
