@file:OptIn(kotlinx.cinterop.UnsafeNumber::class)

package maryk.rocksdb

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import maryk.asSizeT
import platform.posix.FILE
import platform.posix.fclose
import platform.posix.ferror
import platform.posix.fread
import platform.posix.fwrite

internal expect fun openOptionsFile(path: String): CPointer<FILE>?

internal class OptionsSnapshot(val path: String, val file: CPointer<FILE>)

internal expect fun createOptionsSnapshot(sourcePath: String): OptionsSnapshot
internal expect fun deleteOptionsSnapshot(path: String)

internal fun readStoredOptionsBytes(path: String): ByteArray {
    val file = openOptionsFile(path)
        ?: throw RocksDBException("Cannot inspect the stored column-family options in '$path'.")
    return try {
        val buffer = ByteArray(8192)
        val chunks = mutableListOf<ByteArray>()
        var size = 0
        buffer.usePinned { pinned ->
            while (true) {
                val count = fread(pinned.addressOf(0), 1.asSizeT(), buffer.size.asSizeT(), file).toInt()
                if (count > Int.MAX_VALUE - size) throw RocksDBException("Options file is too large: '$path'.")
                if (count > 0) chunks += buffer.copyOf(count)
                size += count
                if (count < buffer.size) {
                    if (ferror(file) != 0) throw RocksDBException("Cannot read options file '$path'.")
                    break
                }
            }
        }
        ByteArray(size).also { result ->
            var offset = 0
            for (chunk in chunks) {
                chunk.copyInto(result, offset)
                offset += chunk.size
            }
        }
    } finally {
        fclose(file)
    }
}

internal inline fun <T> withOptionsSnapshot(sourcePath: String, bytes: ByteArray, load: (String) -> T): T {
    val snapshot = createOptionsSnapshot(sourcePath)
    try {
        try {
            if (bytes.isNotEmpty()) {
                bytes.usePinned { pinned ->
                    if (fwrite(pinned.addressOf(0), 1.asSizeT(), bytes.size.asSizeT(), snapshot.file) != bytes.size.asSizeT()) {
                        throw RocksDBException("Cannot write an OPTIONS snapshot for '$sourcePath'.")
                    }
                }
            }
        } catch (failure: Throwable) {
            fclose(snapshot.file)
            throw failure
        }
        if (fclose(snapshot.file) != 0) throw RocksDBException("Cannot close the OPTIONS snapshot for '$sourcePath'.")
        return load(snapshot.path)
    } finally {
        deleteOptionsSnapshot(snapshot.path)
    }
}
