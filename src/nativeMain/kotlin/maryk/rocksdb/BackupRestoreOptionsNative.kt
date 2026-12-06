package maryk.rocksdb

internal actual fun ColumnFamilyOptions.clearBackupRestorePaths() {
    configureCfPaths(emptyList())
}
