package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SstFileManagerTest {
    init {
        loadRocksDBLibrary()
    }

    @Test
    fun createsManagerWithDeletionSettings() {
        getDefaultEnv().use { env ->
            createSstFileManager(env, 4096, 0.125, 1024).use { manager ->
                assertEquals(4096L, manager.getDeleteRateBytesPerSecond())
                assertEquals(0.125, manager.getMaxTrashDBRatio())
            }
        }
    }

    @Test
    fun configureLimitsAndRates() {
        val maxSpace = 64L * 1024 * 1024
        val bufferSize = 10L * 1024 * 1024
        val deleteRate = 52L * 1024 * 1024
        val trashRatio = 0.2

        getDefaultEnv().use { env ->
            SstFileManager(env).use { manager ->
                assertEquals(0, manager.getDeleteRateBytesPerSecond())
                manager.setMaxAllowedSpaceUsage(maxSpace)
                manager.setCompactionBufferSize(bufferSize)
                manager.setDeleteRateBytesPerSecond(deleteRate)
                manager.setMaxTrashDBRatio(trashRatio)

                assertFalse(manager.isMaxAllowedSpaceReached())
                assertFalse(manager.isMaxAllowedSpaceReachedIncludingCompactions())
                assertEquals(deleteRate, manager.getDeleteRateBytesPerSecond())
                assertEquals(trashRatio, manager.getMaxTrashDBRatio(), 1e-6)
            }
        }
    }

    @Test
    fun totalSizeStartsAtZero() {
        getDefaultEnv().use { env ->
            SstFileManager(env).use { manager ->
                assertEquals(0, manager.getTotalSize())
                assertEquals(0.25, manager.getMaxTrashDBRatio(), 1e-6)
            }
        }
    }

    @Test
    fun databaseOptionsAttachManagerToLiveSstWrites() {
        getDefaultEnv().use { env ->
            SstFileManager(env).use { manager ->
                DBOptions().setCreateIfMissing(true).setSstFileManager(manager).use { options ->
                    ColumnFamilyOptions().use { familyOptions ->
                        openRocksDB(options, familyOptions, createTestDBFolder("db-sst-manager")).use { db ->
                            db.put(byteArrayOf(1), byteArrayOf(2))
                            FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                            assertTrue(manager.getTotalSize() > 0)
                            assertTrue(manager.getTrackedFiles().isNotEmpty())
                        }
                    }
                }
            }
        }
    }
}
