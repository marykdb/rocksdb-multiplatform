package maryk.rocksdb

actual typealias Env = org.rocksdb.Env

actual fun getDefaultEnv(): Env = Env.getDefault()

internal fun Env.checkOpenEnvironment() {
    // RocksJava exposes the default and database-owned environments as borrowed RocksEnv views.
    check(isOwningHandle() || this is org.rocksdb.RocksEnv) { "RocksDB environment is closed." }
}
