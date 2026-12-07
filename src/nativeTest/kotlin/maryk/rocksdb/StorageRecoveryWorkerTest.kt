package maryk.rocksdb

import kotlinx.cinterop.toKString
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import platform.posix.getenv
import kotlin.test.Test

class StorageRecoveryWorkerTest {
    @Test
    fun runScenario() {
        val root = getenv(STORAGE_RECOVERY_ROOT)?.toKString() ?: return
        runStorageRecoveryScenario(
            root,
            requireNotNull(getenv(STORAGE_RECOVERY_PHASE)?.toKString()),
            getenv(STORAGE_RECOVERY_MODE)?.toKString(),
        ) { runBlocking { delay(120_000) } }
    }
}
