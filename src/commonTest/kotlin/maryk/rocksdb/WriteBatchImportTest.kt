package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WriteBatchImportTest {
    init { loadRocksDBLibrary() }

    @Test
    fun remapsNamedFamiliesAndKeepsLogDataWithoutWritingDuringImport() {
        val inserted = byteArrayOf(9, 0)
        val payload = ByteArray(150) { it.toByte() }
        openRocksDB(createTestDBFolder("batch-import-source")).use { source ->
            openRocksDB(createTestDBFolder("batch-import-target")).use { target ->
                ColumnFamilyOptions().use { options ->
                    source.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(1), options)).use { sourceFamily ->
                        target.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(2), options)).use { padding ->
                            target.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(3), options)).use { destination ->
                                val bytes = WriteBatch().use { batch ->
                                    batch.put(sourceFamily, inserted, payload)
                                    batch.deleteRange(sourceFamily, byteArrayOf(1), byteArrayOf(4))
                                    batch.put(byteArrayOf(), byteArrayOf())
                                    batch.putLogData(byteArrayOf(6, 0))
                                    batch.data().also { it[0] = 23 }
                                }
                                assertTrue(sourceFamily.getID() != destination.getID())
                                for (key in 1..4) target.put(destination, byteArrayOf(key.toByte()), byteArrayOf(7))
                                assertFailsWith<IllegalArgumentException> { target.importWriteBatch(bytes) }
                                assertFailsWith<IllegalArgumentException> {
                                    target.importWriteBatch(bytes, mapOf(sourceFamily.getID() to sourceFamily))
                                }
                                val closed = target.createColumnFamily(ColumnFamilyDescriptor(byteArrayOf(4), options))
                                    .also { it.close() }
                                assertFailsWith<IllegalStateException> {
                                    target.importWriteBatch(bytes, mapOf(sourceFamily.getID() to closed))
                                }
                                target.importWriteBatch(bytes, mapOf(sourceFamily.getID() to destination)).use { imported ->
                                    assertEquals(3, imported.count())
                                    assertContentEquals(ByteArray(8), imported.data().copyOf(8))
                                    assertNull(target.get(destination, inserted))
                                    assertNull(target[byteArrayOf()])
                                    val logs = mutableListOf<ByteArray>()
                                    imported.iterate(object : WriteBatchHandler() {
                                        override fun logData(blob: ByteArray) { logs += blob }
                                    })
                                    assertContentEquals(byteArrayOf(6, 0), logs.single())
                                    WriteOptions().use { target.write(it, imported) }
                                }
                                assertContentEquals(payload, target.get(destination, inserted))
                                assertNull(target.get(padding, inserted))
                                assertNull(target.get(destination, byteArrayOf(2)))
                                assertContentEquals(byteArrayOf(7), target.get(destination, byteArrayOf(4)))
                                assertContentEquals(byteArrayOf(), target[byteArrayOf()])
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun importsMergeDeleteAndSingleDeleteAsApplicationWrites() {
        StringAppendOperator(",").use { append ->
            Options().setCreateIfMissing(true).setMergeOperator(append).use { options ->
                openRocksDB(options, createTestDBFolder("batch-import-write-types")).use { db ->
                    val single = byteArrayOf(5)
                    val deleted = byteArrayOf(6)
                    val merged = byteArrayOf(7)
                    db.put(single, byteArrayOf(1))
                    db.put(deleted, byteArrayOf(2))
                    db.put(merged, byteArrayOf(3))
                    val bytes = WriteBatch().use { batch ->
                        batch.merge(merged, byteArrayOf(4))
                        batch.delete(deleted)
                        batch.singleDelete(single)
                        batch.data()
                    }
                    db.importWriteBatch(bytes).use { imported -> WriteOptions().use { db.write(it, imported) } }
                    assertNull(db[single])
                    assertNull(db[deleted])
                    assertContentEquals(byteArrayOf(3, ','.code.toByte(), 4), db[merged])
                }
            }
        }
    }

    @Test
    fun rejectsTruncationOverflowCountMismatchAndEngineRecords() {
        val valid = WriteBatch().use { batch ->
            batch.put(byteArrayOf(1), byteArrayOf(2))
            batch.data()
        }
        val wrongCount = valid.copyOf().also { it[8] = 2 }
        val overflow = ByteArray(12) + byteArrayOf(1, -128, -128, -128, -128, 16)
        val unknown = valid + byteArrayOf(127)
        val prepareMarker = ByteArray(12) + byteArrayOf(0x09)
        val timedPut = ByteArray(12).also { it[8] = 1 } + byteArrayOf(0x18, 0, 0)
        openRocksDB(createTestDBFolder("batch-import-invalid")).use { db ->
            for (bytes in listOf(ByteArray(11), valid.copyOf(valid.size - 1), wrongCount, overflow, unknown, prepareMarker, timedPut)) {
                assertFailsWith<IllegalArgumentException> { db.importWriteBatch(bytes).close() }
            }
            assertNull(db[byteArrayOf(1)])
        }
    }
}
