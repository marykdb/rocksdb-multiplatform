package maryk.rocksdb

import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SstFileWriterTest {
    init {
        loadRocksDBLibrary()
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
                            iterator.seekToFirst()
                            assertTrue(iterator.isValid())
                            assertContentEquals("a".encodeToByteArray(), iterator.key())
                            assertContentEquals("1".encodeToByteArray(), iterator.value())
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
