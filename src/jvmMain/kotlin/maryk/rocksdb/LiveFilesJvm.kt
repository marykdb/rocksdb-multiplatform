@file:Suppress("EXTENSION_SHADOWED_BY_MEMBER")

package maryk.rocksdb

actual typealias LiveFiles = org.rocksdb.RocksDB.LiveFiles

actual val LiveFiles.manifestFileSize: Long get() = this.manifestFileSize
actual val LiveFiles.files: List<String> get() = this.files
