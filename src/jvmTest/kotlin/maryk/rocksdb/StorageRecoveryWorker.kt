package maryk.rocksdb

fun main() {
    runStorageRecoveryScenario(
        requireNotNull(System.getenv(STORAGE_RECOVERY_ROOT)),
        requireNotNull(System.getenv(STORAGE_RECOVERY_PHASE)),
        System.getenv(STORAGE_RECOVERY_MODE),
    ) { Thread.sleep(120_000) }
}
