package maryk.rocksdb

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

private const val RESTORE_PREFIX = "maryk-rocksdb-restore-"

internal actual fun createBackupRestoreDirectory(parent: String?): String {
    if (parent != null) {
        val directory = Paths.get(parent).toAbsolutePath().checkRocksJavaRestorePath()
        return Files.createTempDirectory(directory, RESTORE_PREFIX).toString()
    }

    val directory = Files.createTempDirectory(RESTORE_PREFIX)
    return try {
        directory.toAbsolutePath().checkRocksJavaRestorePath().toString()
    } catch (failure: RuntimeException) {
        try {
            Files.delete(directory)
        } catch (cleanupFailure: Exception) {
            failure.addSuppressed(cleanupFailure)
        }
        throw failure
    }
}

private fun Path.checkRocksJavaRestorePath(): Path = apply {
    // RocksJava converts restore paths with JNI's modified UTF-8.
    require(toString().none { it.isSurrogate() }) {
        "A JVM temporary restore path must use Unicode characters in the Basic Multilingual Plane."
    }
}

internal actual fun deleteBackupRestoreDirectory(path: String) {
    Files.walkFileTree(Paths.get(path), object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            Files.delete(file)
            return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
            if (error != null) throw error
            Files.delete(dir)
            return FileVisitResult.CONTINUE
        }
    })
}

internal actual fun ColumnFamilyOptions.clearBackupRestorePaths() {
    // An empty collection makes the pinned binding clear the native vector without using java.nio.file.Path.
    setCfPaths(emptyList())
}
