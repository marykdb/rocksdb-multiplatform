package maryk.rocksdb

import maryk.allocateDirectByteBuffer
import maryk.limit
import maryk.position
import maryk.rocksdb.util.createTestDBFolder
import maryk.wrapByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BufferAndLevelOptionsTest {
    init { loadRocksDBLibrary() }

    @Test
    fun bufferedExistenceHintRespectsWindowsFamiliesAndSnapshots() {
        openRocksDB(createTestDBFolder("buffer-existence-hint")).use { db ->
            ColumnFamilyOptions().use { options ->
                db.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(9), options)).use { family ->
                    db.withSnapshot { read ->
                        db.put(family, byteArrayOf(1, 0), byteArrayOf(2))
                        allocateDirectByteBuffer(4) { key ->
                            key.put(byteArrayOf(99, 1, 0, 99))
                            key.position(1)
                            key.limit(3)
                            assertFalse(db.keyMayExistInBuffer(key, read, family))
                            assertTrue(db.keyMayExistInBuffer(key, columnFamily = family))
                            assertEquals(1, key.position())
                            assertEquals(2, key.remaining())
                            key.position(2)
                            assertFalse(db.keyMayExistInBuffer(key, columnFamily = family))
                        }
                        wrapByteBuffer(byteArrayOf(99, 1, 0, 99)) { key ->
                            key.position(1)
                            key.limit(3)
                            assertTrue(db.keyMayExistInBuffer(key, columnFamily = family))
                            assertFalse(db.keyMayExistInBuffer(key))
                            assertEquals(1, key.position())
                            assertEquals(2, key.remaining())
                        }
                    }
                }
            }
            db.put(byteArrayOf(), byteArrayOf())
            allocateDirectByteBuffer(0) { assertTrue(db.keyMayExistInBuffer(it)) }
        }
    }

    @Test
    fun batchedBufferReadsRespectWindowsAndPreserveResultOrder() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestDBFolder("buffer-batch")).use { db ->
                ColumnFamilyOptions().use { familyOptions ->
                    db.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(9), familyOptions)).use { family ->
                        db.put(family, byteArrayOf(1, 0), byteArrayOf(4, 5, 6))
                        db.put(family, byteArrayOf(), byteArrayOf())
                        verifyBufferBatch(db, family)
                    }
                }
            }
        }
    }

    private fun verifyBufferBatch(db: RocksDB, family: ColumnFamilyHandle) =
        wrapByteBuffer(byteArrayOf(7, 1, 0, 7)) { key ->
            key.position(1)
            key.limit(3)
            wrapByteBuffer(byteArrayOf(99)) { missing ->
                wrapByteBuffer(byteArrayOf()) { empty ->
                    val heap = byteArrayOf(9, 9, 9, 9)
                    wrapByteBuffer(heap) { short ->
                        short.position(1)
                        short.limit(3)
                        allocateDirectByteBuffer(5) { direct ->
                            direct.put(byteArrayOf(8))
                            direct.limit(4)
                            val untouched = byteArrayOf(8)
                            wrapByteBuffer(untouched) { absent ->
                                allocateDirectByteBuffer(0) { zero ->
                                    val keys = listOf(key, missing, key, empty)
                                    val values = listOf(short, absent, direct, zero)
                                    val results = db.multiGetInto(keys, values, columnFamily = family)
                                    assertEquals(
                                        listOf(
                                            BufferGetResult.Found(3, 2), BufferGetResult.NotFound,
                                            BufferGetResult.Found(3, 3), BufferGetResult.Found(0, 0),
                                        ),
                                        results,
                                    )
                                    assertContentEquals(byteArrayOf(9, 4, 5, 9), heap)
                                    assertContentEquals(byteArrayOf(8), untouched)
                                    assertEquals(listOf(3, 0, 4, 0), values.map { it.position() })
                                    assertEquals(1, key.position())
                                    assertEquals(2, key.remaining())
                                    assertContentEquals(byteArrayOf(8, 4, 5, 6), ByteArray(4) { direct[it] })
                                    assertEquals(emptyList(), db.multiGetInto(emptyList(), emptyList()))
                                    assertFailsWith<IllegalArgumentException> { db.multiGetInto(keys, emptyList()) }

                                    Slice(ByteArray(8)).use { timestamp ->
                                        ReadOptions().setTimestamp(timestamp).use { read ->
                                            assertIs<BufferGetResult.Error>(
                                                db.multiGetInto(listOf(key), listOf(absent), read, family).single(),
                                            )
                                            assertEquals(0, absent.position())
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    @Test
    fun cacheOnlyBatchReportsAReadThatWouldNeedDiskIo() {
        Options().setCreateIfMissing(true)
            .setTableFormatConfig(BlockBasedTableConfig().setNoBlockCache(true)).use { options ->
                openRocksDB(options, createTestDBFolder("buffer-batch-cache-only")).use { db ->
                    val key = byteArrayOf(1)
                    db.put(key, byteArrayOf(2))
                    FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                    ReadOptions().setReadTier(ReadTier.BLOCK_CACHE_TIER).use { read ->
                        wrapByteBuffer(key) { input ->
                            wrapByteBuffer(byteArrayOf(7)) { first ->
                                wrapByteBuffer(byteArrayOf(8)) { second ->
                                    val results = db.multiGetInto(listOf(input, input), listOf(first, second), read)
                                    assertIs<BufferGetResult.Error>(results[0])
                                    assertIs<BufferGetResult.Error>(results[1])
                                    assertEquals(listOf(0, 0), listOf(first.position(), second.position()))
                                }
                            }
                        }
                    }
                }
            }
    }

    @Test
    fun additionalLevelMultipliersReachDefaultAndNamedFamiliesAndCanBeCleared() {
        val key = "max_bytes_for_level_multiplier_additional"
        Options().setCreateIfMissing(true).setLevelCompactionDynamicLevelBytes(false).use { options ->
            assertSame(options, options.configureLevelSizeMultipliers(intArrayOf(1, 2, 3)))
            assertFailsWith<IllegalArgumentException> { options.configureLevelSizeMultipliers(intArrayOf(1, 0)) }
            openRocksDB(options, createTestDBFolder("level-multipliers")).use { db ->
                assertEquals("1:2:3", db.effectiveColumnFamilyOptions()[key]?.trim('{', '}'))
                ColumnFamilyOptions().setLevelCompactionDynamicLevelBytes(false).use { familyOptions ->
                    assertSame(familyOptions, familyOptions.configureLevelSizeMultipliers(intArrayOf(1, 4)))
                    assertFailsWith<IllegalArgumentException> {
                        familyOptions.configureLevelSizeMultipliers(intArrayOf(1, -3))
                    }
                    db.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(1), familyOptions)).use { family ->
                        assertEquals("1:4", db.effectiveColumnFamilyOptions(family)[key]?.trim('{', '}'))
                    }
                    familyOptions.configureLevelSizeMultipliers(intArrayOf())
                    db.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(2), familyOptions)).use { family ->
                        assertEquals("1", db.effectiveColumnFamilyOptions(family)[key]?.trim('{', '}'))
                    }
                }
            }
        }
    }
}
