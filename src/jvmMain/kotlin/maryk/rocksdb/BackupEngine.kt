package maryk.rocksdb

actual typealias BackupEngine = org.rocksdb.BackupEngine

actual fun openBackupEngine(env: Env, options: BackupEngineOptions): BackupEngine {
    checkBackupEngineOpenInputs(env, options)
    return BackupEngine.open(env, options)
}

/** Opens a backup engine using options created by RocksJava. */
fun openBackupEngine(env: Env, options: org.rocksdb.BackupEngineOptions): BackupEngine {
    checkBackupEngineOpenInputs(env, options)
    options.backupDir().requireBackupDirectory()
    return BackupEngine.open(env, options)
}

private fun checkBackupEngineOpenInputs(env: Env, options: org.rocksdb.BackupEngineOptions) {
    check(options.isOwningHandle()) { "Backup engine options are closed" }
    env.checkOpenEnvironment()
    options.backupEnv()?.checkOpenEnvironment()
    requireBackupWorkers(options.maxBackgroundOperations())
    require(options.backupRateLimiter() != null || options.backupRateLimit() >= 0) {
        "The backup rate limit must be nonnegative."
    }
    require(options.restoreRateLimiter() != null || options.restoreRateLimit() >= 0) {
        "The restore rate limit must be nonnegative."
    }
}
