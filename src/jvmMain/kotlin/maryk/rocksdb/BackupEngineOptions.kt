package maryk.rocksdb

actual class BackupEngineOptions actual constructor(path: String) :
    org.rocksdb.BackupEngineOptions(path.requireBackupDirectory()) {

    actual override fun setBackupEnv(env: Env): BackupEngineOptions {
        check(isOwningHandle()) { "Backup engine options are closed" }
        env.checkOpenEnvironment()
        super.setBackupEnv(env)
        return this
    }

    actual override fun setShareTableFiles(shareTableFiles: Boolean): BackupEngineOptions {
        super.setShareTableFiles(shareTableFiles)
        return this
    }

    actual override fun setSync(sync: Boolean): BackupEngineOptions {
        super.setSync(sync)
        return this
    }

    actual override fun setDestroyOldData(destroyOldData: Boolean): BackupEngineOptions {
        super.setDestroyOldData(destroyOldData)
        return this
    }

    actual override fun setBackupLogFiles(backupLogFiles: Boolean): BackupEngineOptions {
        super.setBackupLogFiles(backupLogFiles)
        return this
    }

    actual override fun setBackupRateLimit(backupRateLimit: Long): BackupEngineOptions {
        check(isOwningHandle()) { "Backup engine options are closed" }
        super.setBackupRateLimit(backupRateLimit.coerceAtLeast(0))
        return this
    }

    actual override fun setBackupRateLimiter(rateLimiter: RateLimiter): BackupEngineOptions {
        check(isOwningHandle() && rateLimiter.isOwningHandle()) { "Backup options or rate limiter are closed." }
        super.setBackupRateLimiter(rateLimiter)
        return this
    }

    actual override fun setRestoreRateLimit(restoreRateLimit: Long): BackupEngineOptions {
        check(isOwningHandle()) { "Backup engine options are closed" }
        super.setRestoreRateLimit(restoreRateLimit.coerceAtLeast(0))
        return this
    }

    actual override fun setRestoreRateLimiter(rateLimiter: RateLimiter): BackupEngineOptions {
        check(isOwningHandle() && rateLimiter.isOwningHandle()) { "Backup options or rate limiter are closed." }
        super.setRestoreRateLimiter(rateLimiter)
        return this
    }

    actual override fun setShareFilesWithChecksum(shareFilesWithChecksum: Boolean): BackupEngineOptions {
        super.setShareFilesWithChecksum(shareFilesWithChecksum)
        return this
    }

    actual override fun setMaxBackgroundOperations(maxBackgroundOperations: Int): BackupEngineOptions {
        check(isOwningHandle()) { "Backup engine options are closed" }
        requireBackupWorkers(maxBackgroundOperations)
        super.setMaxBackgroundOperations(maxBackgroundOperations)
        return this
    }

    actual override fun setCallbackTriggerIntervalSize(callbackTriggerIntervalSize: Long): BackupEngineOptions {
        check(isOwningHandle()) { "Backup engine options are closed" }
        require(callbackTriggerIntervalSize >= 0) { "The backup callback interval must be nonnegative." }
        super.setCallbackTriggerIntervalSize(callbackTriggerIntervalSize)
        return this
    }
}
