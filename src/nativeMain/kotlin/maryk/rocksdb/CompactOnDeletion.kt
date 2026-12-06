@file:OptIn(kotlinx.cinterop.UnsafeNumber::class)

package maryk.rocksdb

import maryk.asSizeT
import rocksdb.rocksdb_options_add_compact_on_deletion_collector_factory_del_ratio

actual fun Options.addCompactOnDeletionCollector(
    windowSize: Int,
    deletionTrigger: Int,
    deletionRatio: Double,
): Options {
    validateCompactOnDeletionCollector(windowSize, deletionTrigger, deletionRatio)
    checkOwningHandle()
    rocksdb_options_add_compact_on_deletion_collector_factory_del_ratio(
        native, windowSize.asSizeT(), deletionTrigger.asSizeT(), deletionRatio,
    )
    return this
}
