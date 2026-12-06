package maryk.rocksdb

/** An inventory of live files and the valid MANIFEST length at capture time. */
expect class LiveFiles

/** Valid bytes in the captured MANIFEST. The file may grow after capture. */
expect val LiveFiles.manifestFileSize: Long

/** Database-relative file names. RocksDB prefixes these names with a slash. */
expect val LiveFiles.files: List<String>
