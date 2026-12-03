package maryk.rocksdb

actual enum class CompactionReason(
    internal val value: Byte
) {
    kUnknown(0x0),
    kLevelL0FilesNum(0x1),
    kLevelMaxLevelSize(0x2),
    kUniversalSizeAmplification(0x3),
    kUniversalSizeRatio(0x4),
    kUniversalSortedRunNum(0x5),
    kFIFOMaxSize(0x6),
    kFIFOReduceNumFiles(0x7),
    kFIFOTtl(0x8),
    kManualCompaction(0x9),
    kFilesMarkedForCompaction(0x0A),
    kBottommostFiles(0x0B),
    kTtl(0x0C),
    kFlush(0x0D),
    kExternalSstIngestion(0x0E),
    kPeriodicCompaction(0x0F),
    kChangeTemperature(0x10),
    kForcedBlobGC(0x11),
    kRoundRobinTtl(0x12),
    kRefitLevel(0x13);
}

internal fun compactionReasonFromValue(value: UInt): CompactionReason =
    CompactionReason.entries.firstOrNull { it.value.toUByte().toUInt() == value }
        ?: CompactionReason.kUnknown
