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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SstFileWriterTest {
    init {
        loadRocksDBLibrary()
    }

    @Test
    fun writesBufferWindowsAndSlices() {
        val dbPath = createTestDBFolder("SstFileWriterTest_buffers")
        val binaryKey = byteArrayOf('a'.code.toByte(), 0)
        val sstPath = "$dbPath/buffers.sst"
        StringAppendOperator(",").use { append ->
            Options().setCreateIfMissing(true).setMergeOperator(append).use { options ->
                openRocksDB(options, dbPath).use { db ->
                    for (key in listOf("d", "e", "f", "g")) {
                        db.put(key.encodeToByteArray(), "old".encodeToByteArray())
                    }
                    EnvOptions().use { envOptions ->
                        SstFileWriter(envOptions, options).use { writer ->
                            writer.open(sstPath)
                            allocateDirectByteBuffer(4) { key ->
                                key.put(byteArrayOf(99, binaryKey[0], binaryKey[1], 99))
                                key.position(1)
                                key.limit(3)
                                allocateDirectByteBuffer(0) { empty ->
                                    writer.put(key, empty)
                                }
                                assertEquals(3, key.position())

                                key.position(1)
                                allocateDirectByteBuffer(3) { value ->
                                    value.put(byteArrayOf(99, 42, 99))
                                    value.position(1)
                                    value.limit(2)
                                    assertFailsWith<RocksDBException> { writer.put(key, value) }
                                    assertEquals(1, key.position())
                                    assertEquals(1, value.position())
                                    key.put(1, 'a'.code.toByte()).put(2, 1)
                                    writer.put(key, value)
                                    assertEquals(3, key.position())
                                    assertEquals(2, value.position())
                                }
                            }
                            Slice("b").use { key ->
                                Slice("slice").use { value -> writer.put(key, value) }
                            }
                            DirectSlice("xc").use { key ->
                                key.removePrefix(1)
                                DirectSlice("direct").use { value -> writer.put(key, value) }
                            }
                            Slice("d").use { key ->
                                Slice("slice").use { value -> writer.merge(key, value) }
                            }
                            DirectSlice("e").use { key ->
                                DirectSlice("direct").use { value -> writer.merge(key, value) }
                            }
                            Slice("f").use { writer.delete(it) }
                            DirectSlice("g").use { writer.delete(it) }
                            writer.finish()
                        }
                    }
                    IngestExternalFileOptions().use { db.ingestExternalFile(listOf(sstPath), it) }
                    assertContentEquals(ByteArray(0), db[binaryKey])
                    assertContentEquals(byteArrayOf(42), db[byteArrayOf(binaryKey[0], 1)])
                    assertContentEquals("slice".encodeToByteArray(), db["b".encodeToByteArray()])
                    assertContentEquals("direct".encodeToByteArray(), db["c".encodeToByteArray()])
                    assertContentEquals("old,slice".encodeToByteArray(), db["d".encodeToByteArray()])
                    assertContentEquals("old,direct".encodeToByteArray(), db["e".encodeToByteArray()])
                    assertNull(db["f".encodeToByteArray()])
                    assertNull(db["g".encodeToByteArray()])
                }
            }
        }
    }

    @Test
    fun writeAndIngestExternalFile() {
        val dbPath = createTestDBFolder("SstFileWriterTest_ingest")
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, dbPath).use { db ->
                val sstPath = "$dbPath/external.sst"
                EnvOptions().use { envOptions ->
                    SstFileWriter(envOptions, options).use { writer ->
                        writer.open(sstPath)
                        writer.put("a".encodeToByteArray(), "1".encodeToByteArray())
                        writer.put("b".encodeToByteArray(), "2".encodeToByteArray())
                        writer.put("c".encodeToByteArray(), ByteArray(0))
                        writer.finish()
                        assertTrue(writer.fileSize() > 0)
                    }
                }

                SstFileReader(options).use { reader ->
                    ReadOptions().use { readOptions ->
                        assertFailsWith<IllegalStateException> { reader.newIterator(readOptions) }
                    }
                    assertFailsWith<IllegalStateException> { reader.getTableProperties() }
                    assertFailsWith<IllegalStateException> { reader.verifyChecksum() }
                    assertFailsWith<RocksDBException> { reader.open("$dbPath/missing.sst") }
                    assertFailsWith<IllegalStateException> { reader.verifyChecksum() }

                    reader.open(sstPath)
                    reader.verifyChecksum()
                    val properties = reader.getTableProperties()
                    assertEquals(3, properties.numEntries())
                    val closedReadOptions = ReadOptions().also { it.close() }
                    assertFailsWith<IllegalStateException> { reader.newIterator(closedReadOptions) }

                    ReadOptions().use { readOptions ->
                        reader.newIterator(readOptions).use { iterator ->
                            wrapByteBuffer(byteArrayOf(0, 'a'.code.toByte(), 0)) { key ->
                                key.position(1)
                                key.limit(2)
                                iterator.seek(key)
                                assertEquals(2, key.position())
                            }
                            assertTrue(iterator.isValid())
                            assertContentEquals("a".encodeToByteArray(), iterator.key())
                            val bytes = ByteArray(3)
                            wrapByteBuffer(bytes) { output ->
                                output.position(1)
                                assertEquals(1, iterator.value(output))
                                assertEquals(1, output.position())
                                assertEquals(1, output.remaining())
                            }
                            assertContentEquals(byteArrayOf(0, '1'.code.toByte(), 0), bytes)
                            iterator.next()
                            assertTrue(iterator.isValid())
                            assertContentEquals("b".encodeToByteArray(), iterator.key())
                            assertContentEquals("2".encodeToByteArray(), iterator.value())
                        }
                    }

                    assertFailsWith<RocksDBException> { reader.open("$dbPath/missing.sst") }
                    assertFailsWith<IllegalStateException> { reader.getTableProperties() }
                    reader.open(sstPath)
                    reader.verifyChecksum()
                    ReadOptions().use { readOptions ->
                        reader.newIterator(readOptions).use { iterator ->
                            reader.open(sstPath)
                            assertFailsWith<IllegalStateException> { iterator.seekToFirst() }
                        }
                        reader.newIterator(readOptions).use { iterator ->
                            reader.close()
                            assertFailsWith<IllegalStateException> { iterator.seekToFirst() }
                        }
                    }
                }

                IngestExternalFileOptions().use { ingestOptions ->
                    ingestOptions.setMoveFiles(true)
                    db.ingestExternalFile(listOf(sstPath), ingestOptions)
                }

                val loaded = db["a".encodeToByteArray()]
                assertNotNull(loaded)
                assertContentEquals("1".encodeToByteArray(), loaded)

                val emptyValue = db["c".encodeToByteArray()]
                assertNotNull(emptyValue)
                assertContentEquals(ByteArray(0), emptyValue)
            }
        }
    }
}
