package maryk.rocksdb

import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import kotlinx.cinterop.wcstr
import platform.posix._wfopen
import platform.windows.DeleteFileW
import platform.windows.GetTempFileNameW
import platform.windows.GetTempPathW
import platform.windows.MAX_PATH
import platform.windows.WCHARVar

internal actual fun openOptionsFile(path: String) = memScoped {
    _wfopen(path.wcstr.ptr, "rb".wcstr.ptr)
}

internal actual fun createOptionsSnapshot(sourcePath: String): OptionsSnapshot = memScoped {
    val directory = allocArray<WCHARVar>(MAX_PATH)
    val length = GetTempPathW(MAX_PATH.toUInt(), directory).toInt()
    if (length !in 1 until MAX_PATH) throw RocksDBException("Cannot locate the Windows temporary directory.")
    val path = allocArray<WCHARVar>(MAX_PATH)
    if (GetTempFileNameW(directory, "rdb".wcstr.ptr, 0u, path) == 0u) {
        throw RocksDBException("Cannot create an OPTIONS snapshot for '$sourcePath'.")
    }
    val file = _wfopen(path, "wb".wcstr.ptr)
    if (file == null) {
        DeleteFileW(path)
        throw RocksDBException("Cannot open the OPTIONS snapshot for '$sourcePath'.")
    }
    OptionsSnapshot(path.toKString(), file)
}

internal actual fun deleteOptionsSnapshot(path: String) {
    memScoped { DeleteFileW(path.wcstr.ptr) }
}
