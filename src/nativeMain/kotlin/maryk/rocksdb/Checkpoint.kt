package maryk.rocksdb

import cnames.structs.rocksdb_checkpoint_t
import kotlinx.cinterop.CPointer
import maryk.wrapWithErrorThrower
import maryk.wrapWithNullErrorThrower
import rocksdb.rocksdb_checkpoint_export_column_family
import rocksdb.rocksdb_checkpoint_create
import rocksdb.rocksdb_checkpoint_object_create
import rocksdb.rocksdb_checkpoint_object_destroy

actual class Checkpoint
internal constructor(
    private val native: CPointer<rocksdb_checkpoint_t>,
    private val owner: RocksDB,
)
    : RocksObject() {
    actual fun createCheckpoint(checkpointPath: String) = owner.withLifecycleLock {
        checkOwningHandle()
        owner.checkOwningHandle()
        wrapWithErrorThrower { error ->
            // Snapshot writes that may not have a WAL record, as RocksJava does.
            rocksdb_checkpoint_create(native, checkpointPath.checkedNativePath(), 0u, error)
        }
    }

    actual fun exportColumnFamily(
        columnFamilyHandle: ColumnFamilyHandle,
        exportPath: String
    ): ExportImportFilesMetaData = owner.withLifecycleLock {
        checkOwningHandle()
        owner.checkOwningHandle()
        owner.checkOpenColumnFamily(columnFamilyHandle)
        val metadata = Unit.wrapWithNullErrorThrower { error ->
            rocksdb_checkpoint_export_column_family(native, columnFamilyHandle.native, exportPath.checkedNativePath(), error)
        } ?: throw RocksDBException("Unable to export column family to $exportPath")
        ExportImportFilesMetaData(metadata)
    }

    override fun close() = owner.withLifecycleLock {
        if (tryClose()) {
            rocksdb_checkpoint_object_destroy(native)
            owner.unregisterCheckpoint(this)
            super.close()
        }
    }
}

actual fun createCheckpoint(db: RocksDB): Checkpoint = db.withLifecycleLock {
    db.checkOwningHandle()
    val native = Unit.wrapWithNullErrorThrower { error ->
        rocksdb_checkpoint_object_create(db.native, error)
    } ?: throw RocksDBException("Unable to create RocksDB checkpoint object")
    db.registerCheckpoint(Checkpoint(native, db))
}
