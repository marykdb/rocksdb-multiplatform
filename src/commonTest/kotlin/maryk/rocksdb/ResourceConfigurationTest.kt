package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ResourceConfigurationTest {
    init { loadRocksDBLibrary() }

    @Test
    fun optionsExposeAttachedResourcesAndWalRecoveryMode() {
        LRUCache(4L * 1024 * 1024).use { cache ->
            WriteBufferManager(2L * 1024 * 1024, cache).use { manager ->
                SstPartitionerFixedPrefixFactory(2).use { partitioner ->
                    ConcurrentTaskLimiterImpl("configuration", 1).use { limiter ->
                        Options().use { options ->
                            val table = BlockBasedTableConfig()
                            assertNull(options.tableFormatConfig())
                            assertNull(options.rowCache())
                            assertNull(options.configuredWriteBufferManager())
                            assertNull(options.sstPartitionerFactory())
                            assertNull(options.compactionThreadLimiter())
                            assertSame(options, options.setTableFormatConfig(table))
                            assertSame(options, options.setRowCache(cache))
                            assertSame(options, options.setWriteBufferManager(manager))
                            assertSame(options, options.setSstPartitionerFactory(partitioner))
                            assertSame(options, options.setCompactionThreadLimiter(limiter))
                            assertSame(table, options.tableFormatConfig())
                            assertSame(cache, options.rowCache())
                            assertSame(manager, options.configuredWriteBufferManager())
                            assertSame(partitioner, options.sstPartitionerFactory())
                            assertSame(limiter, options.compactionThreadLimiter())
                            for (mode in WALRecoveryMode.entries) {
                                assertSame(options, options.setWalRecoveryMode(mode))
                                assertEquals(mode, options.walRecoveryMode())
                            }
                        }
                        ColumnFamilyOptions().use { options ->
                            assertNull(options.sstPartitionerFactory())
                            assertNull(options.compactionThreadLimiter())
                            options.setSstPartitionerFactory(partitioner)
                            options.setCompactionThreadLimiter(limiter)
                            assertSame(partitioner, options.sstPartitionerFactory())
                            assertSame(limiter, options.compactionThreadLimiter())
                        }
                    }
                }
            }
        }
    }

    @Test
    fun combinedOptionsInstallSingleFilters() {
        RemoveEmptyValueCompactionFilter().use { filter ->
            val db = Options().setCreateIfMissing(true).setDisableAutoCompactions(true).use { options ->
                assertNull(options.compactionFilter())
                assertSame(options, options.setCompactionFilter(filter))
                assertSame(filter, options.compactionFilter())
                openRocksDB(options, createTestDBFolder("options-compaction-filter-single"))
            }
            db.use(::verifyCompactionFilter)
        }
    }

    @Test
    fun defaultFamilyOpensWithACompactionFilterFactory() {
        val factory = object : AbstractCompactionFilterFactory<RemoveEmptyValueCompactionFilter>() {
            override fun name() = "RemoveEmptyValues"
            override fun createCompactionFilter(context: AbstractCompactionFilterContext) =
                RemoveEmptyValueCompactionFilter()
        }
        factory.use {
            val db = DBOptions().setCreateIfMissing(true).use { dbOptions ->
                ColumnFamilyOptions().setDisableAutoCompactions(true).use { options ->
                    assertNull(options.compactionFilterFactory())
                    assertSame(options, options.setCompactionFilterFactory(factory))
                    assertSame(factory, options.compactionFilterFactory())
                    openRocksDB(dbOptions, options, createTestDBFolder("options-compaction-filter-factory"))
                }
            }
            db.use(::verifyCompactionFilter)
        }
    }

    private fun verifyCompactionFilter(db: RocksDB) {
        val removed = byteArrayOf(1)
        val retained = byteArrayOf(2)
        FlushOptions().setWaitForFlush(true).use { flush ->
            repeat(2) { batch ->
                db.put(removed, byteArrayOf())
                db.put(retained, byteArrayOf(batch.toByte()))
                db.flush(flush)
            }
        }
        assertContentEquals(byteArrayOf(), db.get(removed))
        db.compactRange()
        assertNull(db.get(removed))
        assertContentEquals(byteArrayOf(1), db.get(retained))
    }

    @Test
    fun environmentOptionsReturnTheAttachedRateLimiter() {
        RateLimiter(100_000_000).use { first ->
            RateLimiter(200_000_000).use { second ->
                EnvOptions().use { options ->
                    assertNull(options.rateLimiter())
                    options.setRateLimiter(first)
                    assertSame(first, options.rateLimiter())
                    options.setRateLimiter(second)
                    assertSame(second, options.rateLimiter())
                }
            }
        }
    }

    @Test
    fun uint64AdditionUsesTheEngineOperatorForDefaultAndNamedFamilies() {
        val key = byteArrayOf(1)
        val max = ByteArray(8) { -1 }
        val two = byteArrayOf(2, 0, 0, 0, 0, 0, 0, 0)
        val one = byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0)
        Options().setCreateIfMissing(true).setUInt64AddMergeOperator().use { options ->
            openRocksDB(options, createTestDBFolder("uint64-add")).use { db ->
                ColumnFamilyOptions().setUInt64AddMergeOperator().use { familyOptions ->
                    db.createColumnFamily(ColumnFamilyDescriptor("counters".encodeToByteArray(), familyOptions)).use { family ->
                        db.merge(key, max)
                        db.merge(key, two)
                        db.merge(family, key, max)
                        db.merge(family, key, two)
                        FlushOptions().setWaitForFlush(true).use { flush -> db.flush(flush, listOf(family)) }
                        assertContentEquals(one, db.get(key))
                        assertContentEquals(one, db.get(family, key))
                    }
                }
            }
        }
    }

    @Test
    fun realFlushesUseTheSharedRateLimiterAndExposeCounters() {
        RateLimiter(100_000_000, 100_000, 10, RateLimiterMode.ALL_IO, false).use { limiter ->
            assertEquals(0L, limiter.getTotalBytesThrough())
            assertEquals(0L, limiter.getTotalRequests())
            assertTrue(limiter.getSingleBurstBytes() > 0)
            Options().setCreateIfMissing(true).setCompressionType(CompressionType.NO_COMPRESSION).use { options ->
                options.setRateLimiter(limiter)
                openRocksDB(options, createTestDBFolder("ResourceConfigurationTest_rate")).use { db ->
                    repeat(300) { index -> db.put(index.toString().encodeToByteArray(), ByteArray(1024)) }
                    FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                    assertTrue(limiter.getTotalBytesThrough() > 0)
                    assertTrue(limiter.getTotalRequests() > 0)
                    limiter.setBytesPerSecond(200_000_000)
                    assertEquals(200_000_000L, limiter.getBytesPerSecond())
                }
            }
        }
        RateLimiter(100_000_000, 100_000, 10, RateLimiterMode.READS_ONLY).use { limiter ->
            DBOptions().setCreateIfMissing(true).use { options ->
                options.setRateLimiter(limiter)
                ColumnFamilyOptions().use { cfOptions ->
                    val handles = mutableListOf<ColumnFamilyHandle>()
                    try {
                        openRocksDB(options, createTestDBFolder("ResourceConfigurationTest_readRate"),
                            listOf(ColumnFamilyDescriptor(defaultColumnFamily, cfOptions)), handles).use { db ->
                            db.put(byteArrayOf(1), byteArrayOf(2))
                            assertContentEquals(byteArrayOf(2), db.get(byteArrayOf(1)))
                        }
                    } finally { handles.forEach { it.close() } }
                }
            }
        }
        RateLimiter(100_000_000, 100_000, 10, RateLimiterMode.WRITES_ONLY, true).use { limiter ->
            assertTrue(limiter.getBytesPerSecond() in 5_000_000L..100_000_000L)
        }
        RateLimiter(100_000_000).use { limiter ->
            assertEquals(10_000_000L, limiter.getSingleBurstBytes())
        }
    }

    @Test
    fun hyperClockCacheAndPartitionerWorkWithDefaultAndAdditionalFamilies() {
        HyperClockCache(8 * 1024 * 1024L, 0, -1, false).use { cache ->
            SstPartitionerFixedPrefixFactory(2).use { partitioner ->
                Options().setCreateIfMissing(true).setCompressionType(CompressionType.NO_COMPRESSION).use { options ->
                    options.setSstPartitionerFactory(partitioner)
                    options.setTableFormatConfig(BlockBasedTableConfig().setBlockCache(cache))
                    openRocksDB(options, createTestDBFolder("ResourceConfigurationTest_partition")).use { db ->
                        repeat(100) { index -> db.put(byteArrayOf((index / 10).toByte(), index.toByte()), ByteArray(1024) { index.toByte() }) }
                        FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                        db.compactRange()
                        repeat(100) { index ->
                            assertContentEquals(ByteArray(1024) { index.toByte() }, db.get(byteArrayOf((index / 10).toByte(), index.toByte())))
                        }
                        assertTrue(cache.getUsage() > 0)
                        ColumnFamilyOptions().use { cfOptions ->
                            cfOptions.setSstPartitionerFactory(partitioner)
                            cfOptions.setTableFormatConfig(BlockBasedTableConfig().setBlockCache(cache))
                            db.createColumnFamily(ColumnFamilyDescriptor("partitioned".encodeToByteArray(), cfOptions)).use { cf ->
                                db.put(cf, byteArrayOf(1, 2), byteArrayOf(3))
                                FlushOptions().setWaitForFlush(true).use { db.flush(it, cf) }
                                assertContentEquals(byteArrayOf(3), db.get(cf, byteArrayOf(1, 2)))
                            }
                        }
                    }
                }
            }
        }
        HyperClockCache(1024 * 1024L, 1024, 0, true).use { assertTrue(it.getUsage() >= 0) }
    }

    @Test
    fun sharedCompactionLimiterCanPauseAndResumeAutomaticCompactions() {
        ConcurrentTaskLimiterImpl("shared-compactions", 0).use { limiter ->
            assertEquals("shared-compactions", limiter.name())
            assertEquals(0, limiter.outstandingTask())
            Options().setCreateIfMissing(true).setLevel0FileNumCompactionTrigger(2).use { options ->
                options.setCompactionThreadLimiter(limiter)
                openRocksDB(options, createTestDBFolder("ResourceConfigurationTest_compactions")).use { db ->
                    repeat(3) { index ->
                        db.put(byteArrayOf(index.toByte()), byteArrayOf(10))
                        FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                    }
                    assertEquals(3, db.getColumnFamilyMetaData().levels().first().files().size)
                    assertSame(limiter, limiter.setMaxOutstandingTask(1))
                    assertSame(limiter, limiter.resetMaxOutstandingTask())
                    db.compactRange()
                    repeat(3) { assertContentEquals(byteArrayOf(10), db.get(byteArrayOf(it.toByte()))) }
                    ColumnFamilyOptions().use { cfOptions ->
                        cfOptions.setCompactionThreadLimiter(limiter)
                        db.createColumnFamily(ColumnFamilyDescriptor("limited".encodeToByteArray(), cfOptions)).use { cf ->
                            db.put(cf, byteArrayOf(1), byteArrayOf(2))
                            assertContentEquals(byteArrayOf(2), db.get(cf, byteArrayOf(1)))
                        }
                    }
                }
            }
        }
    }
}
