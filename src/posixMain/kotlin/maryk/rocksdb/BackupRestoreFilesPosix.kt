package maryk.rocksdb

import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import platform.posix.EEXIST
import platform.posix.ENOENT
import platform.posix.ENOTEMPTY
import platform.posix.errno
import platform.posix.getenv
import platform.posix.mkdtemp
import platform.posix.rmdir
import platform.posix.unlink
import rocksdb.maryk_backup_restore_close_dir
import rocksdb.maryk_backup_restore_open_dir
import rocksdb.maryk_backup_restore_read_dir

internal actual fun createBackupRestoreDirectory(parent: String?): String = memScoped {
    val directory = parent ?: getenv("TMPDIR")?.toKString()?.takeIf { it.isNotEmpty() } ?: "/tmp"
    val template = "${directory.trimEnd('/')}/maryk-rocksdb-restore-XXXXXX".checkedNativePath().cstr.ptr
    mkdtemp(template)?.toKString()
        ?: throw RocksDBException("Cannot create a temporary backup restore directory in '$directory' (errno=$errno).")
}

internal actual fun deleteBackupRestoreDirectory(path: String) {
    // Unlink files and symbolic links. Descend only when rmdir identifies a nonempty directory.
    if (unlink(path) == 0 || rmdir(path) == 0) return
    val error = errno
    if (error == ENOENT) return
    if (error != ENOTEMPTY && error != EEXIST) {
        throw RocksDBException("Cannot remove temporary restore path '$path' (errno=$error).")
    }

    val directory = maryk_backup_restore_open_dir(path)
        ?: throw RocksDBException("Cannot list temporary restore directory '$path' (errno=$errno).")
    try {
        while (true) {
            val entry = maryk_backup_restore_read_dir(directory)
            if (entry == null) {
                val readError = errno
                if (readError != 0) {
                    throw RocksDBException("Cannot read temporary restore directory '$path' (errno=$readError).")
                }
                break
            }
            val name = entry.toKString()
            if (name != "." && name != "..") deleteBackupRestoreDirectory("$path/$name")
        }
    } finally {
        maryk_backup_restore_close_dir(directory)
    }

    if (rmdir(path) != 0) {
        throw RocksDBException("Cannot remove temporary restore directory '$path' (errno=$errno).")
    }
}
