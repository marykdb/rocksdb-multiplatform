package maryk.rocksdb

data class RocksDBVersion(val major: Int, val minor: Int, val patch: Int) {
    override fun toString(): String = "$major.$minor.$patch"
}

/**
 * Returns the loaded RocksJava version on JVM and the statically linked bundle
 * version on Native. Call [loadRocksDBLibrary] before querying on JVM.
 *
 * @throws IllegalStateException if the version is unavailable.
 */
expect fun rocksDBVersion(): RocksDBVersion
