package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ColumnFamilyNativeTest {
    @Test
    fun fileDeletionDoesNotExtendTheInclusiveEndpoint() {
        val begin = byteArrayOf(0)
        val end = byteArrayOf(1)
        val nextKey = byteArrayOf(1, 0)
        val options = Options().setCreateIfMissing(true)
            .setDisableAutoCompactions(true).setLevelCompactionDynamicLevelBytes(false)
        options.use {
            openRocksDB(options, createTestDBFolder("column-family-file-delete-range")).use { db ->
                db.getDefaultColumnFamily().use { family ->
                    db.put(family, nextKey, nextKey)
                    FlushOptions().setWaitForFlush(true).use { db.flush(it, family) }
                    val files = db.getLiveFilesMetaData().map { it.fileName() }
                    CompactionOptions().use { db.compactFiles(it, family, files, 1) }
                    assertEquals(1, db.getLiveFilesMetaData().single().level())

                    val error = assertFailsWith<RocksDBException> {
                        db.deleteFilesInRanges(family, listOf(begin, nextKey), includeEnd = false)
                    }
                    assertEquals(StatusCode.NotSupported, error.getStatus()?.getCode())
                    assertContentEquals(nextKey, db.get(family, nextKey))

                    db.deleteFilesInRanges(family, listOf(begin, end), includeEnd = true)
                    assertContentEquals(nextKey, db.get(family, nextKey))
                    db.deleteFilesInRanges(family, listOf(begin, nextKey), includeEnd = true)
                    assertNull(db.get(family, nextKey))
                }
            }
        }
    }

    @Test
    fun databaseOperationsRejectForeignColumnFamilyHandles() {
        val key = byteArrayOf(1)
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestDBFolder("column-family-owner")).use { owner ->
                owner.getDefaultColumnFamily().use { foreign ->
                    openOptimisticTransactionDB(options, createTestDBFolder("column-family-other")).use { db ->
                        db.put(key, byteArrayOf(2))
                        assertFailsWith<IllegalArgumentException> { db.put(foreign, key, byteArrayOf(9)) }
                        assertFailsWith<IllegalArgumentException> { db.keyExists(foreign, key) }
                        ReadOptions().use { reads ->
                            WriteOptions().use { writes ->
                                db.beginTransaction(writes).use { tx ->
                                    assertFailsWith<IllegalArgumentException> { tx.get(reads, foreign, key) }
                                }
                            }
                            WriteBatchWithIndex().use { batch ->
                                assertFailsWith<IllegalArgumentException> {
                                    batch.getFromBatchAndDB(db, foreign, reads, key)
                                }
                                db.newIterator(reads).use { base ->
                                    assertFailsWith<IllegalArgumentException> {
                                        batch.newIteratorWithBase(foreign, base).close()
                                    }
                                    base.seekToFirst()
                                    assertTrue(base.isValid())
                                }
                            }
                        }
                        assertContentEquals(byteArrayOf(2), db.get(key))
                    }
                }
            }
        }
    }

    @Test
    fun optimisticDatabaseAndBorrowedBaseCanShareHandlesAndSnapshots() {
        val key = byteArrayOf(1)
        val value = byteArrayOf(2)
        Options().setCreateIfMissing(true).use { options ->
            openOptimisticTransactionDB(options, createTestDBFolder("column-family-base-view")).use { db ->
                db.getBaseDB().use { base ->
                    base.put(key, value)
                    db.getDefaultColumnFamily().use { family ->
                        requireNotNull(db.getSnapshot()).use { snapshot ->
                            ReadOptions().setSnapshot(snapshot).use { reads ->
                                assertContentEquals(value, base.get(family, reads, key))
                            }
                            base.releaseSnapshot(snapshot)
                            assertFalse(snapshot.isOwningHandle())
                        }
                    }
                    base.getDefaultColumnFamily().use { family ->
                        assertContentEquals(value, db.get(family, key))
                    }
                    requireNotNull(base.getSnapshot()).use { snapshot ->
                        db.releaseSnapshot(snapshot)
                        assertFalse(snapshot.isOwningHandle())
                    }
                }
            }
        }
    }

    @Test
    fun listColumnFamiliesPreservesEmbeddedNulNames() {
        val dbPath = createTestDBFolder("ColumnFamilyNativeTest_binary_names")
        val name = byteArrayOf('c'.code.toByte(), 0, 'f'.code.toByte(), 0x80.toByte(), 0xff.toByte())

        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, dbPath).use { db ->
                ColumnFamilyOptions().use { columnFamilyOptions ->
                    val handle = db.createColumnFamilies(columnFamilyOptions, listOf(name)).single()
                    try {
                        db.put(handle, "key".encodeToByteArray(), "value".encodeToByteArray())
                        FlushOptions().setWaitForFlush(true).use { flushOptions ->
                            db.flush(flushOptions, handle)
                        }
                        assertTrue(db.getLiveFilesMetaData().any { it.columnFamilyName().contentEquals(name) })
                        assertTrue(db.getColumnFamilyMetaData(handle).name().contentEquals(name))
                    } finally {
                        handle.close()
                    }
                }
            }

            assertTrue(listColumnFamilies(options, dbPath).any { it.contentEquals(name) })
        }

        ColumnFamilyOptions().use { columnFamilyOptions ->
            val descriptors = listOf(
                ColumnFamilyDescriptor(defaultColumnFamily, columnFamilyOptions),
                ColumnFamilyDescriptor(name, columnFamilyOptions),
            )
            val handles = mutableListOf<ColumnFamilyHandle>()
            DBOptions().use { dbOptions ->
                openRocksDB(dbOptions, dbPath, descriptors, handles).use { db ->
                    try {
                        assertTrue(handles[1].getName().contentEquals(name))
                        assertTrue(db.get(handles[1], "key".encodeToByteArray())!!.contentEquals("value".encodeToByteArray()))
                    } finally {
                        handles.forEach { it.close() }
                    }
                }
            }
        }
    }
}
