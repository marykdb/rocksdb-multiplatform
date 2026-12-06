package maryk.rocksdb

import maryk.rocksdb.util.IntComparator
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OptionInspectionTest {
    init { loadRocksDBLibrary() }

    @Test
    fun combinesAndSplitsEngineOptionsWithoutMutatingInputs() {
        IntComparator(null).use { comparator ->
            DBOptions().setCreateIfMissing(true).use { dbOptions ->
                ColumnFamilyOptions().setComparator(comparator).setWriteBufferSize(1L shl 20).use { cfOptions ->
                    dbOptions.withCombinedOptions(cfOptions) { combined ->
                        assertTrue(combined.createIfMissing())
                        assertEquals(cfOptions.writeBufferSize(), combined.writeBufferSize())
                        combined.withOptionComponents { dbPart, cfPart ->
                            assertTrue(dbPart.createIfMissing())
                            assertEquals(cfOptions.writeBufferSize(), cfPart.writeBufferSize())
                            dbPart.setCreateIfMissing(false)
                            cfPart.setWriteBufferSize(2L shl 20)
                        }
                        assertTrue(combined.createIfMissing())
                        assertEquals(cfOptions.writeBufferSize(), combined.writeBufferSize())
                        openRocksDB(combined, createTestDBFolder("combined-options")).use { db ->
                            val negative = byteArrayOf(-1, -1, -1, -1)
                            db.put(byteArrayOf(0, 0, 0, 1), byteArrayOf(1))
                            db.put(negative, byteArrayOf(2))
                            db.newIterator().use { iterator ->
                                iterator.seekToFirst()
                                assertContentEquals(negative, iterator.key())
                            }
                        }
                    }
                }
            }
        }
        val closed = DBOptions().also { it.close() }
        assertFailsWith<IllegalStateException> { closed.withEnvironmentOptions {} }
    }

    @Test
    fun optionComponentsPreserveTheConfiguredEnvironment() {
        MemEnv(getDefaultEnv()).use { env ->
            DBOptions().setEnv(env).setCreateIfMissing(true).use { dbOptions ->
                ColumnFamilyOptions().use { cfOptions ->
                    dbOptions.withCombinedOptions(cfOptions) { combined ->
                        assertSame(env, combined.getEnv())
                        combined.withOptionComponents { dbPart, _ ->
                            assertSame(env, dbPart.getEnv())
                        }
                    }
                }
            }
        }
    }

    @Test
    fun optionComponentsPreserveTheConfiguredCompactionFilter() {
        RemoveEmptyValueCompactionFilter().use { filter ->
            DBOptions().setCreateIfMissing(true).use { dbOptions ->
                ColumnFamilyOptions().setCompactionFilter(filter).use { familyOptions ->
                    dbOptions.withCombinedOptions(familyOptions) { combined ->
                        assertSame(filter, combined.compactionFilter())
                        combined.withOptionComponents { _, familyPart ->
                            assertSame(filter, familyPart.compactionFilter())
                        }
                    }
                }
            }
        }
    }

    @Test
    fun openRejectsClosedCompactionFilters() {
        val filter = RemoveEmptyValueCompactionFilter()
        val path = createTestDBFolder("closed-compaction-filter")
        Options().setCreateIfMissing(true).setCompactionFilter(filter).use { combined ->
            ColumnFamilyOptions().setCompactionFilter(filter).use { familyOptions ->
                filter.close()
                assertFailsWith<IllegalStateException> { openRocksDB(combined, path).close() }
                DBOptions().setCreateIfMissing(true).use { options ->
                    val descriptors = listOf(ColumnFamilyDescriptor(defaultColumnFamily, familyOptions))
                    val handles = mutableListOf<ColumnFamilyHandle>()
                    assertFailsWith<IllegalStateException> { openRocksDB(options, path, descriptors, handles).close() }
                    assertTrue(handles.isEmpty())
                }
            }
        }
    }

    @Test
    fun readsDerivedEnvironmentAndDetachedConfiguration() {
        DBOptions().setUseDirectReads(true).setBytesPerSync(4096).use { db ->
            db.withEnvironmentOptions { env ->
                assertTrue(env.useDirectReads())
                assertEquals(4096L, env.bytesPerSync())
                env.setUseDirectReads(false)
                assertFalse(env.useDirectReads())
                assertTrue(db.useDirectReads())
            }
        }

        val compression = listOf(CompressionType.NO_COMPRESSION, CompressionType.LZ4_COMPRESSION)
        val multipliers = intArrayOf(1, 2, 4)
        ColumnFamilyOptions().use { cf ->
            cf.setCompressionPerLevel(compression).configureLevelSizeMultipliers(multipliers)
            assertEquals(compression, cf.levelCompression())
            assertContentEquals(multipliers, cf.additionalLevelMultipliers())
            cf.additionalLevelMultipliers()[0] = 9
            assertContentEquals(multipliers, cf.additionalLevelMultipliers())
            assertTrue(cf.memtableFactoryName().isNotBlank())
            assertTrue(cf.configuredTableFactoryName().isNotBlank())
            cf.configureMemTable(HashLinkedListMemTableConfig())
            assertEquals("HashLinkedListRepFactory", cf.memtableFactoryName())
        }
        Options().use { combined ->
            combined.setCompressionPerLevel(compression).configureLevelSizeMultipliers(multipliers)
            assertEquals(compression, combined.levelCompression())
            assertContentEquals(multipliers, combined.additionalLevelMultipliers())
        }
    }

    @Test
    fun readsLiveColumnFamilySettingsAndKeepsBinaryNameAfterClose() {
        val name = byteArrayOf(65, 0, -4)
        val compressionByLevel = listOf(
            CompressionType.NO_COMPRESSION, CompressionType.LZ4_COMPRESSION, CompressionType.LZ4_COMPRESSION,
        )
        val multipliers = intArrayOf(1, 2, 4)
        val configuration = openRocksDB(createTestDBFolder("live-family-configuration")).use { db ->
            ColumnFamilyOptions().setWriteBufferSize(1L shl 20)
                .setNumLevels(3)
                .setLevelCompactionDynamicLevelBytes(false)
                .setMaxBytesForLevelMultiplier(6.5)
                .setLevel0FileNumCompactionTrigger(5)
                .setCompressionPerLevel(compressionByLevel)
                .use { options ->
                    db.createColumnFamily(ColumnFamilyDescriptor(name, options)).use { handle ->
                        val previous = handle.readConfiguration()
                        val defaultOptions = db.effectiveColumnFamilyOptions()
                        mutableLevelSizingOptionsBuilder(7, multipliers).use { builder ->
                            builder.setWriteBufferSize(2L shl 20)
                                .setLevel0FileNumCompactionTrigger(8)
                                .setSoftPendingCompactionBytesLimit(32L shl 20)
                                .setHardPendingCompactionBytesLimit(64L shl 20)
                                .build().use { db.setOptions(handle, it) }
                        }
                        assertEquals(defaultOptions, db.effectiveColumnFamilyOptions())
                        val updated = handle.readConfiguration()
                        assertEquals(1L shl 20, previous.writeBufferSize)
                        assertEquals(6.5, previous.maxBytesForLevelMultiplier)
                        assertEquals(5, previous.level0FileNumCompactionTrigger)
                        assertEquals(previous.maxBytesForLevelBase, updated.maxBytesForLevelBase)
                        assertEquals(previous.targetFileSizeBase, updated.targetFileSizeBase)
                        updated
                    }
                }
        }
        assertEquals(2L shl 20, configuration.writeBufferSize)
        assertEquals(3, configuration.numLevels)
        assertFalse(configuration.levelCompactionDynamicLevelBytes)
        assertEquals(7.0, configuration.maxBytesForLevelMultiplier)
        assertEquals(8, configuration.level0FileNumCompactionTrigger)
        assertEquals(32L shl 20, configuration.softPendingCompactionBytesLimit)
        assertEquals(64L shl 20, configuration.hardPendingCompactionBytesLimit)
        assertEquals(compressionByLevel, configuration.levelCompression())
        assertContentEquals(multipliers, configuration.additionalLevelMultipliers())
        configuration.additionalLevelMultipliers()[0] = 9
        assertContentEquals(multipliers, configuration.additionalLevelMultipliers())
        assertContentEquals(name, configuration.name())
        configuration.name()[0] = 0
        assertContentEquals(name, configuration.name())
    }

    @Test
    fun createsEnginePresets() {
        smallDatabaseOptions().use { combined ->
            smallDatabaseDbOptions().use { db ->
                smallDatabaseColumnFamilyOptions().use { cf ->
                    assertEquals(db.maxOpenFiles(), combined.maxOpenFiles())
                    assertEquals(cf.writeBufferSize(), combined.writeBufferSize())
                }
            }
        }
        legacyOptions(4, 6).use { combined ->
            legacyColumnFamilyOptions(4, 6).use { cf ->
                assertEquals(cf.writeBufferSize(), combined.writeBufferSize())
            }
        }
        LRUCache(1L shl 20).use { cache ->
            smallDatabaseColumnFamilyOptions(cache).use { cf ->
                assertEquals(2L shl 20, cf.writeBufferSize())
            }
        }
        assertFailsWith<IllegalArgumentException> { legacyOptions(0, 1) }
    }
}
