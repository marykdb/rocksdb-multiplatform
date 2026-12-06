package maryk.rocksdb

import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.windows.CreateDirectoryW
import platform.windows.DeleteFileW
import platform.windows.ERROR_ALREADY_EXISTS
import platform.windows.ERROR_FILE_NOT_FOUND
import platform.windows.ERROR_NO_MORE_FILES
import platform.windows.ERROR_PATH_NOT_FOUND
import platform.windows.FILE_ATTRIBUTE_DIRECTORY
import platform.windows.FILE_ATTRIBUTE_REPARSE_POINT
import platform.windows.FindClose
import platform.windows.FindFirstFileW
import platform.windows.FindNextFileW
import platform.windows.GetFileAttributesW
import platform.windows.GetLastError
import platform.windows.GetTempPathW
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.MAX_PATH
import platform.windows.RemoveDirectoryW
import platform.windows.WCHARVar
import platform.windows.WIN32_FIND_DATAW
import kotlin.random.Random

internal actual fun createBackupRestoreDirectory(parent: String?): String {
    val directory = parent ?: memScoped {
        val buffer = allocArray<WCHARVar>(MAX_PATH)
        val length = GetTempPathW(MAX_PATH.toUInt(), buffer).toInt()
        if (length !in 1 until MAX_PATH) throw RocksDBException("Cannot locate the Windows temporary directory.")
        buffer.toKString()
    }
    repeat(16) {
        val suffix = Random.nextLong().toULong().toString(16)
        val path = "${directory.trimEnd('/', '\\')}/maryk-rocksdb-restore-$suffix".checkedNativePath()
        if (CreateDirectoryW(path, null) != 0) return path
        val error = GetLastError()
        if (error != ERROR_ALREADY_EXISTS.toUInt()) {
            throw RocksDBException("Cannot create a temporary backup restore directory in '$directory' (error=$error).")
        }
    }
    throw RocksDBException("Cannot create a unique temporary backup restore directory in '$directory'.")
}

internal actual fun deleteBackupRestoreDirectory(path: String) {
    val attributes = GetFileAttributesW(path)
    if (attributes == UInt.MAX_VALUE) {
        val error = GetLastError()
        if (error == ERROR_FILE_NOT_FOUND.toUInt() || error == ERROR_PATH_NOT_FOUND.toUInt()) return
        throw RocksDBException("Cannot inspect temporary restore path '$path' (error=$error).")
    }

    val isDirectory = (attributes and FILE_ATTRIBUTE_DIRECTORY.toUInt()) != 0u
    if (isDirectory && (attributes and FILE_ATTRIBUTE_REPARSE_POINT.toUInt()) == 0u) {
        deleteRestoreDirectoryContents(path)
    }
    val removed = if (isDirectory) RemoveDirectoryW(path) else DeleteFileW(path)
    if (removed == 0) throw RocksDBException("Cannot remove temporary restore path '$path' (error=${GetLastError()}).")
}

private fun deleteRestoreDirectoryContents(path: String): Unit = memScoped {
    val entry = alloc<WIN32_FIND_DATAW>()
    val directory = FindFirstFileW("$path/*", entry.ptr)
    if (directory == null || directory == INVALID_HANDLE_VALUE) {
        val error = GetLastError()
        if (error == ERROR_FILE_NOT_FOUND.toUInt()) return@memScoped
        throw RocksDBException("Cannot list temporary restore directory '$path' (error=$error).")
    }
    try {
        do {
            val name = entry.cFileName.toKString()
            if (name != "." && name != "..") deleteBackupRestoreDirectory("$path/$name")
        } while (FindNextFileW(directory, entry.ptr) != 0)
        val error = GetLastError()
        if (error != ERROR_NO_MORE_FILES.toUInt()) {
            throw RocksDBException("Cannot list temporary restore directory '$path' (error=$error).")
        }
    } finally {
        FindClose(directory)
    }
}
