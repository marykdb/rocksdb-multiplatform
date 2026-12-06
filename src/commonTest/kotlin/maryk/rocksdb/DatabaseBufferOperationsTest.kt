package maryk.rocksdb

import maryk.ByteBuffer
import maryk.allocateDirectByteBuffer
import maryk.limit
import maryk.position
import maryk.rocksdb.util.createTestDBFolder
import maryk.wrapByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class DatabaseBufferOperationsTest {
    init { loadRocksDBLibrary() }

    @Test
    fun readsAndWritesBufferWindowsInBothFamilies() {
        val keyBytes = byteArrayOf(1, 0)
        val initial = byteArrayOf(4, 5)
        StringAppendOperator(",").use { append ->
            Options().setCreateIfMissing(true).setMergeOperator(append).use { options ->
                openRocksDB(options, createTestDBFolder("db-buffer-windows")).use { db ->
                    ColumnFamilyOptions().setMergeOperator(append).use { familyOptions ->
                        db.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(9), familyOptions)).use { family ->
                            WriteOptions().use { write ->
                                withInputWindow(keyBytes) { key ->
                                    withInputWindow(initial) { value ->
                                        db.putFromBuffers(write, key, value)
                                        assertEquals(3, key.position())
                                        assertEquals(3, value.position())
                                        key.position(1)
                                        value.position(1)
                                        db.putFromBuffers(write, key, value, family)
                                    }
                                    key.position(1)
                                    verifyReads(db, key, family)
                                    withInputWindow(byteArrayOf(6)) { value ->
                                        db.mergeFromBuffers(write, key, value, family)
                                        assertEquals(3, key.position())
                                        assertEquals(2, value.position())
                                    }
                                    assertContentEquals(byteArrayOf(4, 5, ','.code.toByte(), 6), db.get(family, keyBytes))
                                    assertContentEquals(initial, db[keyBytes])
                                    key.position(1)
                                    db.deleteFromBuffer(write, key, family)
                                    assertEquals(3, key.position())
                                    assertNull(db.get(family, keyBytes))
                                    key.position(1)
                                    db.deleteFromBuffer(write, key)
                                    assertNull(db[keyBytes])
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun verifyReads(db: RocksDB, key: ByteBuffer, family: ColumnFamilyHandle) {
        allocateDirectByteBuffer(4) { output ->
            output.put(byteArrayOf(99, 99, 99, 99))
            output.position(1)
            output.limit(2)
            assertEquals(BufferGetResult.Found(2, 1), db.getInto(key, output, columnFamily = family))
            assertEquals(2, output.position())
            output.limit(4)
            assertContentEquals(byteArrayOf(99, 4, 99, 99), ByteArray(4) { output[it] })
        }
        val outputBytes = byteArrayOf(99, 99, 99, 99)
        wrapByteBuffer(outputBytes) { output ->
            output.position(1)
            output.limit(3)
            assertEquals(BufferKeyHint.Cached(2, 2), db.keyMayExistInto(key, output))
            assertEquals(3, output.position())
            assertContentEquals(byteArrayOf(99, 4, 5, 99), outputBytes)
        }
        assertEquals(1, key.position())
        assertEquals(2, key.remaining())
    }

    @Test
    fun mixedFamilyReadsPreserveOrderAndUseTheSuppliedSnapshot() {
        val keyBytes = byteArrayOf(1, 0)
        openRocksDB(createTestDBFolder("db-buffer-mixed-families")).use { db ->
            ColumnFamilyOptions().use { options ->
                db.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(9), options)).use { family ->
                    db.put(keyBytes, byteArrayOf(4))
                    db.put(family, keyBytes, byteArrayOf(5, 6))
                    db.withSnapshot { read ->
                        db.put(family, keyBytes, byteArrayOf(7))
                        withInputWindow(keyBytes) { key ->
                            withInputWindow(byteArrayOf(99)) { absent ->
                                val first = ByteArray(1)
                                val second = ByteArray(2)
                                wrapByteBuffer(first) { a ->
                                    wrapByteBuffer(second) { b ->
                                        allocateDirectByteBuffer(0) { empty ->
                                            assertEquals(
                                                listOf(BufferGetResult.Found(2, 1), BufferGetResult.Found(1, 1), BufferGetResult.NotFound),
                                                db.multiGetIntoFamilies(listOf(family, null, family), listOf(key, key, absent), listOf(a, b, empty), read),
                                            )
                                            assertContentEquals(byteArrayOf(5), first)
                                            assertContentEquals(byteArrayOf(4, 0), second)
                                            assertEquals(1, key.position())
                                            assertEquals(1, absent.position())
                                            read.setReadTier(ReadTier.BLOCK_CACHE_TIER)
                                            a.position(0)
                                            b.position(0)
                                            assertEquals(
                                                listOf(BufferGetResult.Found(2, 1), BufferGetResult.Found(1, 1)),
                                                db.multiGetIntoFamilies(listOf(family, null), listOf(key, key), listOf(a, b), read),
                                            )
                                            assertFailsWith<IllegalArgumentException> {
                                                db.multiGetIntoFamilies(emptyList(), listOf(key), listOf(a), read)
                                            }
                                        }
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
    fun distinguishesEmptyValuesAndMissingKeysAndPreservesPositionsOnFailure() {
        openRocksDB(createTestDBFolder("db-buffer-failure")).use { db ->
            WriteOptions().use { write ->
                db.put(byteArrayOf(), byteArrayOf())
                allocateDirectByteBuffer(0) { empty ->
                    allocateDirectByteBuffer(0) { output ->
                        assertEquals(BufferGetResult.Found(0, 0), db.getInto(empty, output))
                        assertEquals(BufferKeyHint.Cached(0, 0), db.keyMayExistInto(empty, output))
                        withInputWindow(byteArrayOf(1)) { missing ->
                            assertEquals(BufferGetResult.NotFound, db.getInto(missing, output))
                            assertEquals(BufferKeyHint.NotFound, db.keyMayExistInto(missing, output))
                        }
                    }
                }
                withInputWindow(byteArrayOf(1)) { key ->
                    withInputWindow(byteArrayOf(2)) { value ->
                        assertFailsWith<RocksDBException> { db.mergeFromBuffers(write, key, value) }
                        assertEquals(1, key.position())
                        assertEquals(1, value.position())
                    }
                }
            }
        }
    }

    @Test
    fun cacheOnlyProbeDistinguishesAValueThatWouldNeedDiskIo() {
        Options().setCreateIfMissing(true)
            .setTableFormatConfig(BlockBasedTableConfig().setNoBlockCache(true)).use { options ->
                openRocksDB(options, createTestDBFolder("db-buffer-probe-no-cache")).use { db ->
                    val keyBytes = byteArrayOf(1)
                    db.put(keyBytes, byteArrayOf(2))
                    FlushOptions().setWaitForFlush(true).use { db.flush(it) }
                    ReadOptions().setReadTier(ReadTier.BLOCK_CACHE_TIER).use { read ->
                        withInputWindow(keyBytes) { key ->
                            val bytes = byteArrayOf(99)
                            wrapByteBuffer(bytes) { output ->
                                assertEquals(BufferKeyHint.MayExist, db.keyMayExistInto(key, output, read))
                                assertIs<BufferGetResult.Error>(db.getInto(key, output, read))
                                assertEquals(1, key.position())
                                assertEquals(0, output.position())
                                assertContentEquals(byteArrayOf(99), bytes)
                            }
                        }
                    }
                }
            }
    }

    private fun withInputWindow(bytes: ByteArray, block: (ByteBuffer) -> Unit) {
        allocateDirectByteBuffer(bytes.size + 2) { buffer ->
            buffer.put(byteArrayOf(99))
            buffer.put(bytes)
            buffer.put(byteArrayOf(99))
            buffer.position(1)
            buffer.limit(bytes.size + 1)
            block(buffer)
        }
    }
}
