package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RocksDB114ParityTest {
    init {
        loadRocksDBLibrary()
    }

    @Test
    fun metadataReadsPreserveSnapshotVisibilityAndKeyOrder() {
        val emptyKey = byteArrayOf()
        val key = byteArrayOf(1, 0, 2)
        val missing = byteArrayOf(2)
        val oldValue = byteArrayOf(3, 0, 4)
        val newValue = byteArrayOf(5)

        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestDBFolder("metadata-read-parity")).use { db ->
                ColumnFamilyOptions().use { familyOptions ->
                    db.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(65), familyOptions)).use { other ->
                        db.getDefaultColumnFamily().use { default ->
                            db.put(emptyKey, byteArrayOf())
                            db.put(other, key, oldValue)
                            val snapshot = assertNotNull(db.getSnapshot())
                            try {
                                db.delete(emptyKey)
                                db.put(other, key, newValue)
                                db.put(key, newValue)

                                ReadOptions().setSnapshot(snapshot).use { read ->
                                    with(db.getWithMetadata(read, emptyKey)) {
                                        assertContentEquals(byteArrayOf(), value)
                                        assertTrue(timestamp.isEmpty())
                                        assertTrue(newerVersionPresent)
                                    }
                                    with(db.getWithMetadata(other, read, key)) {
                                        assertContentEquals(oldValue, value)
                                        assertTrue(newerVersionPresent)
                                    }
                                    val defaultResults = db.multiGetWithMetadataAsList(read, listOf(key, emptyKey, missing))
                                    assertNull(defaultResults[0].value)
                                    assertContentEquals(byteArrayOf(), defaultResults[1].value)
                                    assertNull(defaultResults[2].value)
                                    assertEquals(listOf(true, true, false), defaultResults.map { it.newerVersionPresent })

                                    val mixedResults = db.multiGetWithMetadataAsList(
                                        read, listOf(other, default, other), listOf(key, emptyKey, missing),
                                    )
                                    assertContentEquals(oldValue, mixedResults[0].value)
                                    assertContentEquals(byteArrayOf(), mixedResults[1].value)
                                    assertNull(mixedResults[2].value)
                                    assertEquals(listOf(true, true, false), mixedResults.map { it.newerVersionPresent })
                                    assertTrue(db.multiGetWithMetadataAsList(read, emptyList()).isEmpty())
                                    assertFailsWith<IllegalArgumentException> {
                                        db.multiGetWithMetadataAsList(read, emptyList(), listOf(key))
                                    }
                                }

                                ReadOptions().setSnapshot(snapshot).setReadTier(ReadTier.PERSISTED_TIER).use { read ->
                                    assertFailsWith<RocksDBException> { db.getWithMetadata(read, key) }
                                    assertFailsWith<RocksDBException> { db.multiGetWithMetadataAsList(read, listOf(key)) }
                                }

                                ReadOptions().use { read ->
                                    val result = db.getWithMetadata(read, key)
                                    assertContentEquals(newValue, result.value)
                                    assertFalse(result.newerVersionPresent)
                                }
                            } finally {
                                db.releaseSnapshot(snapshot)
                                snapshot.close()
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun metadataBatchValidatesDatabaseAndColumnFamilyHandles() {
        val key = byteArrayOf(1)
        val db = openRocksDB(createTestDBFolder("metadata-read-handle-validation"))
        ReadOptions().use { read ->
            db.use {
                openRocksDB(createTestDBFolder("metadata-read-foreign-handle")).use { foreign ->
                    foreign.getDefaultColumnFamily().use { family ->
                        assertFailsWith<IllegalArgumentException> {
                            db.multiGetWithMetadataAsList(read, listOf(family), listOf(key))
                        }
                    }
                }
                ColumnFamilyOptions().use { options ->
                    val family = db.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(65), options))
                    family.close()
                    assertFailsWith<IllegalStateException> {
                        db.multiGetWithMetadataAsList(read, listOf(family), listOf(key))
                    }
                }
            }
            assertFailsWith<IllegalStateException> {
                db.multiGetWithMetadataAsList(read, emptyList())
            }
        }
    }

    @Test
    fun managedApisDistinguishTheBorrowedDefaultFamilyFromAClosedHandle() {
        val key = byteArrayOf(1)
        val value = byteArrayOf(2)
        ReadOptions().use { read ->
            openRocksDB(createTestDBFolder("borrowed-default-family")).use { db ->
                db.put(key, value)
                db.getDefaultColumnFamily().use { family ->
                    val records = db.multiGetWithMetadataAsList(read, listOf(family), listOf(key))
                    assertContentEquals(value, records.single().value)
                    assertContentEquals(defaultColumnFamily, family.readConfiguration().name())
                }
            }

            DBOptions().setCreateIfMissing(true).use { options ->
                ColumnFamilyOptions().use { familyOptions ->
                    val descriptors = listOf(ColumnFamilyDescriptor(defaultColumnFamily, familyOptions))
                    val handles = mutableListOf<ColumnFamilyHandle>()
                    openRocksDB(options, createTestDBFolder("closed-default-family"), descriptors, handles).use { db ->
                        db.put(key, value)
                        val defaultHandle = handles.single()
                        defaultHandle.close()
                        assertFailsWith<IllegalStateException> {
                            db.multiGetWithMetadataAsList(read, listOf(defaultHandle), listOf(key))
                        }
                        assertFailsWith<IllegalStateException> { db.effectiveColumnFamilyOptions(defaultHandle) }
                        assertContentEquals(value, db.multiGetWithMetadataAsList(read, listOf(key)).single().value)
                    }
                }
            }
        }
    }

    @Test
    fun configurationReachesTheEngine() {
        Options().use { options ->
            verifyManifestOption(options)
            val config = BlockBasedTableConfig().setFormatVersion(8)
            assertEquals(OptimizeKeyCommonPrefix.kIfFastSeek, config.optimizeKeyCommonPrefix())
            assertSame(config, config.setOptimizeKeyCommonPrefix(OptimizeKeyCommonPrefix.kEnabled))
            assertEquals(OptimizeKeyCommonPrefix.kEnabled, config.optimizeKeyCommonPrefix())
            options.setCreateIfMissing(true).setTableFormatConfig(config)
            openRocksDB(options, createTestDBFolder("prefix-optimization-format-8")).use { db ->
                val key = byteArrayOf(1, 0, 2)
                db.put(key, key)
                FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                assertContentEquals(key, db.get(key))
                assertEquals(8L, db.tableProperties().values.single().formatVersion())
            }
        }
        DBOptions().use { verifyManifestOption(it) }

        CompactRangeOptions().use { options ->
            assertFalse(options.skipMissingBlobFiles())
            assertSame(options, options.setSkipMissingBlobFiles(true))
            assertTrue(options.skipMissingBlobFiles())
        }
        ImportColumnFamilyOptions().use { options ->
            assertFalse(options.rejectTooOldFile())
            assertSame(options, options.setRejectTooOldFile(true))
            assertTrue(options.rejectTooOldFile())
        }
        IngestExternalFileOptions().use { options ->
            assertFalse(options.rejectTooOldFile())
            assertSame(options, options.setRejectTooOldFile(true))
            assertTrue(options.rejectTooOldFile())
        }
        LRUCache(4L * 1024 * 1024).use { cache ->
            WriteBufferManager(2L * 1024 * 1024, cache, true, WriteBufferManagerFlushPolicy.FLUSH_LARGEST).use { manager ->
                assertEquals(WriteBufferManagerFlushPolicy.FLUSH_LARGEST, manager.flushPolicy())
                manager.setFlushPolicy(WriteBufferManagerFlushPolicy.FLUSH_LARGEST_ACROSS_DBS)
                assertEquals(WriteBufferManagerFlushPolicy.FLUSH_LARGEST_ACROSS_DBS, manager.flushPolicy())
            }
        }
    }

    @Test
    fun readPoolAndWalIteratorAreAvailableInCommon() {
        val env = getDefaultEnv()
        val previous = env.getBackgroundThreads(Priority.READ)
        try {
            val count = if (previous == 1) 2 else 1
            env.setBackgroundThreads(count, Priority.READ)
            assertEquals(count, env.getBackgroundThreads(Priority.READ))
        } finally {
            env.setBackgroundThreads(previous, Priority.READ)
        }

        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestDBFolder("wal-iterator-parity")).use { db ->
                val before = db.getLatestSequenceNumber()
                db.put(byteArrayOf(1), byteArrayOf(2))
                val iterator: WalIterator = db.getUpdatesSince(before + 1)
                iterator.use {
                    it.status()
                    assertTrue(it.isValid())
                    val batch = it.getBatch()
                    batch.writeBatch().use { writeBatch ->
                        assertEquals(before + 1, batch.sequenceNumber())
                        assertEquals(1, writeBatch.count())
                    }
                }
            }
        }
    }

    private fun <T : DBOptionsInterface<T>> verifyManifestOption(options: T) {
        assertFalse(options.trackOptionsFileNumberInManifest())
        assertSame(options, options.setTrackOptionsFileNumberInManifest(true))
        assertTrue(options.trackOptionsFileNumberInManifest())
    }
}
