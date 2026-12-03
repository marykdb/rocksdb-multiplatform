package maryk.rocksdb

import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import platform.posix.close
import platform.posix.fdopen
import platform.posix.fopen
import platform.posix.getenv
import platform.posix.mkstemp
import platform.posix.unlink

internal actual fun openOptionsFile(path: String) = fopen(path, "rb")

internal actual fun createOptionsSnapshot(sourcePath: String): OptionsSnapshot = memScoped {
    val tempDir = getenv("TMPDIR")?.toKString()?.takeIf { it.isNotBlank() } ?: "/tmp"
    val sourceDir = sourcePath.substringBeforeLast('/', ".").ifEmpty { "/" }
    for (directory in listOf(tempDir, sourceDir).distinct()) {
        val template = "$directory/maryk-rocksdb-options.XXXXXX".cstr.ptr
        val descriptor = mkstemp(template)
        if (descriptor >= 0) {
            val path = template.toKString()
            val file = fdopen(descriptor, "wb")
            if (file != null) return@memScoped OptionsSnapshot(path, file)
            close(descriptor)
            unlink(path)
        }
    }
    throw RocksDBException("Cannot create an OPTIONS snapshot for '$sourcePath'.")
}

internal actual fun deleteOptionsSnapshot(path: String) {
    unlink(path)
}
