package maryk.rocksdb

import org.rocksdb.TablePropertiesCollectorFactory

actual fun Options.addCompactOnDeletionCollector(
    windowSize: Int,
    deletionTrigger: Int,
    deletionRatio: Double,
): Options {
    validateCompactOnDeletionCollector(windowSize, deletionTrigger, deletionRatio)
    check(isOwningHandle) { "Options is closed" }
    val existing = tablePropertiesCollectorFactory()
    try {
        TablePropertiesCollectorFactory.NewCompactOnDeletionCollectorFactory(
            windowSize.toLong(), deletionTrigger.toLong(), deletionRatio,
        ).use { setTablePropertiesCollectorFactory(existing + it) }
    } finally {
        existing.forEach { it.close() }
    }
    return this
}
