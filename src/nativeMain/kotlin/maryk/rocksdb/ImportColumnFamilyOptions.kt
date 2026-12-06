@file:OptIn(ExperimentalForeignApi::class)

package maryk.rocksdb

import cnames.structs.rocksdb_import_column_family_options_t
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import maryk.toBoolean
import maryk.toUByte
import rocksdb.rocksdb_import_column_family_options_get_reject_too_old_file
import rocksdb.rocksdb_import_column_family_options_set_reject_too_old_file
import rocksdb.rocksdb_import_column_family_options_create
import rocksdb.rocksdb_import_column_family_options_destroy
import rocksdb.rocksdb_import_column_family_options_get_move_files
import rocksdb.rocksdb_import_column_family_options_set_move_files

actual class ImportColumnFamilyOptions internal constructor(
    internal val native: CPointer<rocksdb_import_column_family_options_t>,
    private var moveFilesValue: Boolean,
) : RocksObject() {

    actual constructor() : this(
        requireNotNull(rocksdb_import_column_family_options_create()) {
            "Unable to allocate import column-family options"
        },
        false
    )

    actual fun setMoveFiles(moveFiles: Boolean): ImportColumnFamilyOptions {
        checkOwningHandle()
        moveFilesValue = moveFiles
        rocksdb_import_column_family_options_set_move_files(native, moveFiles.toUByte())
        return this
    }

    actual fun moveFiles(): Boolean {
        checkOwningHandle()
        moveFilesValue = rocksdb_import_column_family_options_get_move_files(native) != 0.toUByte()
        return moveFilesValue
    }

    override fun close() {
        if (tryClose()) {
            rocksdb_import_column_family_options_destroy(native)
            super.close()
        }
    }

    actual fun setRejectTooOldFile(rejectTooOldFile: Boolean): ImportColumnFamilyOptions {
        checkOwningHandle()
        rocksdb_import_column_family_options_set_reject_too_old_file(native, rejectTooOldFile.toUByte())
        return this
    }

    actual fun rejectTooOldFile(): Boolean {
        checkOwningHandle()
        return rocksdb_import_column_family_options_get_reject_too_old_file(native).toBoolean()
    }
}
