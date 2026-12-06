package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class PortableWriteBatchTest {
    init { loadRocksDBLibrary() }

    @Test
    fun replaysBinaryNamedFamiliesWithDifferentDestinationIds() {
        val firstName = byteArrayOf(0, -1, 65)
        val secondName = byteArrayOf(0, -2, 65)
        val key = byteArrayOf(1)
        val (envelope, sourceIds) = openRocksDB(createTestDBFolder("portable-batch-source")).use { source ->
            ColumnFamilyOptions().use { options ->
                source.createColumnFamily(ColumnFamilyDescriptor(firstName, options)).use { first ->
                    source.createColumnFamily(ColumnFamilyDescriptor(secondName, options)).use { second ->
                        WriteBatch().use { batch ->
                            batch.put(first, key, byteArrayOf(10))
                            batch.put(second, key, byteArrayOf(20))
                            batch.put(key, byteArrayOf(30))
                            batch.putLogData(byteArrayOf(40, 0))

                            assertFailsWith<IllegalArgumentException> {
                                source.exportPortableWriteBatch(batch, listOf(first))
                            }
                            val exported = source.exportPortableWriteBatch(batch, listOf(first, second))
                            assertContentEquals(exported, source.exportPortableWriteBatch(batch, listOf(second, first)))
                            exported to (first.getID() to second.getID())
                        }
                    }
                }
            }
        }

        openRocksDB(createTestDBFolder("portable-batch-destination")).use { target ->
            ColumnFamilyOptions().use { options ->
                target.createColumnFamily(ColumnFamilyDescriptor(secondName, options)).use { second ->
                    target.createColumnFamily(ColumnFamilyDescriptor(firstName, options)).use { first ->
                        assertNotEquals(sourceIds.first, first.getID())
                        assertNotEquals(sourceIds.second, second.getID())
                        WriteOptions().use { write ->
                            assertFailsWith<IllegalArgumentException> {
                                target.replayPortableWriteBatch(envelope, write, listOf(first))
                            }
                            assertNull(target.get(first, key))
                            assertNull(target.get(second, key))
                            assertNull(target[key])

                            val handles = listOf(first, second)
                            target.importPortableWriteBatch(envelope, handles).use { imported ->
                                assertEquals(3, imported.count())
                                assertNull(target[key])
                                val logs = mutableListOf<ByteArray>()
                                imported.iterate(object : WriteBatchHandler() {
                                    override fun logData(blob: ByteArray) { logs += blob }
                                })
                                assertContentEquals(byteArrayOf(40, 0), logs.single())
                            }
                            target.replayPortableWriteBatch(envelope, write, handles)
                        }
                        assertContentEquals(byteArrayOf(10), target.get(first, key))
                        assertContentEquals(byteArrayOf(20), target.get(second, key))
                        assertContentEquals(byteArrayOf(30), target[key])
                    }
                }
            }
        }
    }

    @Test
    fun checksVersionAndChecksumAndSupportsDefaultFamilyWithoutHandles() {
        // V1 header, a 12-byte empty RocksDB batch, and CRC-32 of the preceding bytes.
        val emptyBatchFixture = "5257424501000000000000000c0000000000000000000000000000002a86b5c9".hexToByteArray()
        val unsupportedVersion = "5257424502000000000000000c000000000000000000000000000000022fab91".hexToByteArray()
        // Valid CRCs, but one table has an unused family and the other is missing ID 7.
        val unusedFamily = "525742450100000001000000070000000200000000ff0c0000000000000000000000000000007b8fff63".hexToByteArray()
        val missingFamily = "52574245010000000000000012000000000000000000000001000000050701610162bd36e5b9".hexToByteArray()

        openRocksDB(createTestDBFolder("portable-batch-format")).use { db ->
            WriteBatch().use { empty ->
                assertContentEquals(emptyBatchFixture, db.exportPortableWriteBatch(empty))
            }
            db.importPortableWriteBatch(emptyBatchFixture).use { assertEquals(0, it.count()) }

            val envelope = WriteBatch().use { batch ->
                batch.put(byteArrayOf(1), byteArrayOf(2))
                db.exportPortableWriteBatch(batch)
            }
            val corrupted = envelope.copyOf().also { it[it.lastIndex - Int.SIZE_BYTES] = 3 }
            val corruptedChecksum = envelope.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            WriteOptions().use { write ->
                for (bytes in listOf(
                    unsupportedVersion, unusedFamily, missingFamily, corrupted, corruptedChecksum,
                    envelope.copyOf(envelope.size - 1), envelope + 0.toByte(),
                )) {
                    assertFailsWith<IllegalArgumentException> { db.replayPortableWriteBatch(bytes, write) }
                    assertNull(db[byteArrayOf(1)])
                }
                write.setIgnoreMissingColumnFamilies(true)
                db.replayPortableWriteBatch(envelope, write)
            }
            assertContentEquals(byteArrayOf(2), db[byteArrayOf(1)])
        }
    }

    @Test
    fun replaysSingleDeleteOnRegularDatabase() {
        openRocksDB(createTestDBFolder("portable-batch-single-delete")).use { db ->
            val key = byteArrayOf(1)
            db.put(key, byteArrayOf(2))
            WriteBatch().use { batch ->
                batch.singleDelete(key)
                WriteOptions().use { write ->
                    db.replayPortableWriteBatch(db.exportPortableWriteBatch(batch), write)
                }
            }
            assertNull(db[key])
        }
    }

    @Test
    fun rejectsTwoDestinationHandlesWithTheSameBinaryName() {
        val name = byteArrayOf(0, -1)
        val key = byteArrayOf(1)
        openRocksDB(createTestDBFolder("portable-batch-ambiguous-family")).use { db ->
            ColumnFamilyOptions().use { options ->
                val descriptor = ColumnFamilyDescriptor(name, options)
                db.createColumnFamily(descriptor).use { original ->
                    val envelope = WriteBatch().use { batch ->
                        batch.put(key, byteArrayOf(2))
                        batch.put(original, key, byteArrayOf(3))
                        db.exportPortableWriteBatch(batch, listOf(original))
                    }
                    db.dropColumnFamily(original)
                    db.createColumnFamily(descriptor).use { replacement ->
                        WriteOptions().use { write ->
                            assertFailsWith<IllegalArgumentException> {
                                db.replayPortableWriteBatch(envelope, write, listOf(original, replacement))
                            }
                            assertNull(db[key])
                            assertNull(db.get(replacement, key))
                            write.setIgnoreMissingColumnFamilies(true)
                            assertFailsWith<IllegalArgumentException> {
                                db.replayPortableWriteBatch(envelope, write, listOf(original))
                            }
                            assertNull(db[key])
                            assertNull(db.get(replacement, key))
                            write.setIgnoreMissingColumnFamilies(false)
                            db.replayPortableWriteBatch(envelope, write, listOf(replacement))
                        }
                        assertContentEquals(byteArrayOf(2), db[key])
                        assertContentEquals(byteArrayOf(3), db.get(replacement, key))
                    }
                }
            }
        }
    }
}
