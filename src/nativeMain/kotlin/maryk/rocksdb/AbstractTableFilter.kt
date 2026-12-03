package maryk.rocksdb

import cnames.structs.rocksdb_table_filter_t
import cnames.structs.rocksdb_tableproperties_t
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.staticCFunction
import maryk.toUByte
import rocksdb.rocksdb_table_filter_create

actual abstract class AbstractTableFilter protected actual constructor() : RocksCallbackObject() {
    internal fun createNativeCopy(): CPointer<rocksdb_table_filter_t> {
        checkOwningHandle()
        val stableRef = StableRef.create(this)
        return try {
            rocksdb_table_filter_create(
                stableRef.asCPointer(),
                staticCFunction(::tableFilterDestructor),
                staticCFunction(::tableFilterCallback),
            ) ?: error("Unable to create table filter")
        } catch (throwable: Throwable) {
            stableRef.dispose()
            throw throwable
        }
    }

    protected actual abstract fun filter(tableProperties: TableProperties): Boolean

    internal fun shouldInclude(tableProperties: TableProperties): Boolean = filter(tableProperties)

    override fun close() = super.close()
}

private fun tableFilterDestructor(state: COpaquePointer?) {
    try {
        state?.asStableRef<AbstractTableFilter>()?.dispose()
    } catch (_: Throwable) {
    }
}

private fun tableFilterCallback(
    state: COpaquePointer?,
    properties: CPointer<rocksdb_tableproperties_t>?,
): UByte {
    val shouldInclude = try {
        val filter = state?.asStableRef<AbstractTableFilter>()?.get() ?: return 0u
        val tableProperties = properties ?: return 0u
        filter.shouldInclude(TableProperties(tableProperties))
    } catch (_: Throwable) {
        false
    }
    return shouldInclude.toUByte()
}
