package maryk.rocksdb

import maryk.assertContentEquals
import maryk.allocateDirectByteBuffer
import maryk.limit
import maryk.position
import maryk.rocksdb.util.createTestDBFolder
import maryk.wrapByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RocksIteratorTest {
    private fun createTestFolder() = createTestDBFolder("RocksIteratorTest")

    @Test
    fun seeksAndCopiesUsingOnlyTheRequestedBufferWindow() {
        openRocksDB(createTestFolder()).use { db ->
            val key = byteArrayOf(1, 0, 3)
            val value = byteArrayOf(5, 6, 7, 8)
            db.put(byteArrayOf(), byteArrayOf(0))
            db.put(key, value)
            db.put(byteArrayOf(3), byteArrayOf())
            db.newIterator().use { iterator ->
                wrapByteBuffer(byteArrayOf(99, 1, 0, 3, 99)) { seek ->
                    seek.position(1)
                    seek.limit(4)
                    assertTrue(db.keyExistsInBuffer(seek))
                    assertEquals(1, seek.position())
                    iterator.seek(seek)
                    assertEquals(4, seek.position())
                }
                val destination = ByteArray(5) { -1 }
                assertEquals(3, iterator.key(destination, 1, 2))
                assertContentEquals(byteArrayOf(-1, 1, 0, -1, -1), destination)
                assertEquals(4, iterator.value(ByteArray(0)))
                assertFailsWith<IndexOutOfBoundsException> { iterator.key(destination, 4, 2) }

                allocateDirectByteBuffer(8) { output ->
                    output.position(2)
                    assertEquals(4, iterator.value(output))
                    assertEquals(2, output.position())
                    assertEquals(4, output.remaining())
                    val actual = ByteArray(4)
                    output[actual]
                    assertContentEquals(value, actual)
                }
                allocateDirectByteBuffer(4) { seek ->
                    seek.put(byteArrayOf(99, 1, 0, 3))
                    seek.position(1)
                    assertTrue(db.keyExistsInBuffer(seek))
                    assertEquals(1, seek.position())
                    seek.put(1, 2)
                    seek.limit(2)
                    assertFalse(db.keyExistsInBuffer(seek))
                    iterator.seekForPrev(seek)
                    assertEquals(2, seek.position())
                    assertContentEquals(key, iterator.key())
                }
                iterator.seekToLast()
                assertEquals(0, iterator.value(destination, destination.size, 0))
            }
            allocateDirectByteBuffer(0) { assertTrue(db.keyExistsInBuffer(it)) }
        }
    }

    @Test
    fun refresh() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestFolder()).use { db ->
                db.put("key1".encodeToByteArray(), "value1".encodeToByteArray())

                db.newIterator().use { iterator ->
                    iterator.seekToFirst()
                    assertTrue(iterator.isValid())

                    db.put("key2".encodeToByteArray(), "value2".encodeToByteArray())
                    iterator.refresh()
                    iterator.seek("key2".encodeToByteArray())

                    assertTrue(iterator.isValid())
                    assertContentEquals("key2".encodeToByteArray(), iterator.key())
                }
            }
        }
    }

    @Test
    fun refreshWithSnapshot() {
        Options().setCreateIfMissing(true).use { options ->
            openRocksDB(options, createTestFolder()).use { db ->
                db.put("key1".encodeToByteArray(), "value1".encodeToByteArray())
                val snapshot = requireNotNull(db.getSnapshot())
                try {
                    db.newIterator().use { iterator ->
                        db.put("key2".encodeToByteArray(), "value2".encodeToByteArray())
                        iterator.refresh(snapshot)
                        iterator.seek("key2".encodeToByteArray())

                        assertFalse(iterator.isValid())
                    }
                } finally {
                    db.releaseSnapshot(snapshot)
                    snapshot.close()
                }
            }
        }
    }

    @Test
    fun rocksIterator() {
        Options().apply {
            setCreateIfMissing(true)
            setCreateMissingColumnFamilies(true)
        }.use { options ->
            openRocksDB(
                options,
                createTestFolder()
            ).use { db ->
                db.put("key1".encodeToByteArray(), "value1".encodeToByteArray())
                db.put("key2".encodeToByteArray(), "value2".encodeToByteArray())

                db.newIterator().use { iterator ->
                    iterator.seekToFirst()
                    assertTrue(iterator.isValid())
                    assertContentEquals("key1".encodeToByteArray(), iterator.key())
                    assertContentEquals("value1".encodeToByteArray(), iterator.value())
                    iterator.next()
                    assertTrue(iterator.isValid())
                    assertContentEquals("key2".encodeToByteArray(), iterator.key())
                    assertContentEquals("value2".encodeToByteArray(), iterator.value())
                    iterator.next()
                    assertFalse(iterator.isValid())
                    iterator.seekToLast()
                    iterator.prev()
                    assertTrue(iterator.isValid())
                    assertContentEquals("key1".encodeToByteArray(), iterator.key())
                    assertContentEquals("value1".encodeToByteArray(), iterator.value())
                    iterator.seekToFirst()
                    iterator.seekToLast()
                    assertTrue(iterator.isValid())
                    assertContentEquals("key2".encodeToByteArray(), iterator.key())
                    assertContentEquals("value2".encodeToByteArray(),iterator.value())
                    iterator.status()
                }

                db.newIterator().use { iterator ->
                    iterator.seek("key0".encodeToByteArray())
                    assertTrue(iterator.isValid())
                    assertContentEquals("key1".encodeToByteArray(), iterator.key())

                    iterator.seek("key1".encodeToByteArray())
                    assertTrue(iterator.isValid())
                    assertContentEquals("key1".encodeToByteArray(), iterator.key())

                    iterator.seek("key1.5".encodeToByteArray())
                    assertTrue(iterator.isValid())
                    assertContentEquals("key2".encodeToByteArray(), iterator.key())

                    iterator.seek("key2".encodeToByteArray())
                    assertTrue(iterator.isValid())
                    assertContentEquals("key2".encodeToByteArray(), iterator.key())

                    iterator.seek("key3".encodeToByteArray())
                    assertFalse(iterator.isValid())
                }

                db.newIterator().use { iterator ->
                    iterator.seekForPrev("key0".encodeToByteArray())
                    assertFalse(iterator.isValid())

                    iterator.seekForPrev("key1".encodeToByteArray())
                    assertTrue(iterator.isValid())
                    assertContentEquals("key1".encodeToByteArray(), iterator.key())

                    iterator.seekForPrev("key1.5".encodeToByteArray())
                    assertTrue(iterator.isValid())
                    assertContentEquals("key1".encodeToByteArray(), iterator.key())

                    iterator.seekForPrev("key2".encodeToByteArray())
                    assertTrue(iterator.isValid())
                    assertContentEquals("key2".encodeToByteArray(), iterator.key())

                    iterator.seekForPrev("key3".encodeToByteArray())
                    assertTrue(iterator.isValid())
                    assertContentEquals("key2".encodeToByteArray(), iterator.key())
                }
            }
        }
    }

    @Test
    fun rocksIteratorSupportsEmptyKeyAndValue() {
        Options().apply {
            setCreateIfMissing(true)
        }.use { options ->
            openRocksDB(
                options,
                createTestFolder()
            ).use { db ->
                db.put(ByteArray(0), ByteArray(0))

                db.newIterator().use { iterator ->
                    iterator.seekToFirst()
                    assertTrue(iterator.isValid())
                    assertContentEquals(ByteArray(0), iterator.key())
                    assertContentEquals(ByteArray(0), iterator.value())
                    iterator.next()
                    assertFalse(iterator.isValid())
                }
            }
        }
    }

    @Test
    fun rocksIteratorWithPrefix() {
        Options().apply {
            setCreateIfMissing(true)
            setCreateMissingColumnFamilies(true)
            useFixedLengthPrefixExtractor(3)
        }.use { options ->
            openRocksDB(
                options,
                createTestFolder()+"-prefix"
            ).use { db ->
                db.put("kex1".encodeToByteArray(), "valueX".encodeToByteArray())
                db.put("key1".encodeToByteArray(), "value1".encodeToByteArray())
                db.put("key2".encodeToByteArray(), "value2".encodeToByteArray())
                db.put("kez1".encodeToByteArray(), "valueZ".encodeToByteArray())

                ReadOptions().also {
                    it.setPrefixSameAsStart(true)
                }.use { readOptions ->
                    db.newIterator(readOptions).use { iterator ->
                        assertFalse(iterator.isValid())

                        iterator.seek("key".encodeToByteArray())
                        assertTrue(iterator.isValid())
                        assertContentEquals("key1".encodeToByteArray(), iterator.key())

                        iterator.next()
                        assertTrue(iterator.isValid())
                        assertContentEquals("key2".encodeToByteArray(), iterator.key())

                        iterator.next()
                        assertFalse(iterator.isValid())
                    }

                    db.newIterator(readOptions).use { iterator ->
                        assertFalse(iterator.isValid())

                        iterator.seekForPrev("key4".encodeToByteArray())
                        assertTrue(iterator.isValid())
                        assertContentEquals("key2".encodeToByteArray(), iterator.key())

                        iterator.prev()
                        assertTrue(iterator.isValid())
                        assertContentEquals("key1".encodeToByteArray(), iterator.key())

                        iterator.prev()
                        assertFalse(iterator.isValid())
                    }
                }
            }
        }
    }

    @Test
    fun emptyUpperBoundExcludesAllKeys() {
        Options().apply {
            setCreateIfMissing(true)
        }.use { options ->
            openRocksDB(
                options,
                createTestFolder() + "-empty-upper-bound"
            ).use { db ->
                db.put("key".encodeToByteArray(), "value".encodeToByteArray())

                ReadOptions().apply {
                    setIterateUpperBound(Slice(ByteArray(0)))
                }.use { readOptions ->
                    db.newIterator(readOptions).use { iterator ->
                        iterator.seekToFirst()
                        assertFalse(iterator.isValid())
                    }
                }
            }
        }
    }

    @Test
    fun rocksIteratorWithPrefixOverColumnFamily() {
        DBOptions().apply {
            setCreateIfMissing(true)
            setCreateMissingColumnFamilies(true)
        }.use { options ->
            val cfOptions = ColumnFamilyOptions().apply {
                useFixedLengthPrefixExtractor(3)
            }

            val defaultCfDesc = ColumnFamilyDescriptor(defaultColumnFamily)
            val cfDesc = ColumnFamilyDescriptor("test".encodeToByteArray(), cfOptions)
            val handles = mutableListOf<ColumnFamilyHandle>()

            openRocksDB(
                options,
                createTestFolder()+"-prefix-cf",
                listOf(defaultCfDesc, cfDesc),
                handles,
            ).use { db ->
                val cfHandle = handles[1]

                db.put(cfHandle, "kex1".encodeToByteArray(), "valueX".encodeToByteArray())
                db.put(cfHandle, "key1".encodeToByteArray(), "value1".encodeToByteArray())
                db.put(cfHandle, "key2".encodeToByteArray(), "value2".encodeToByteArray())
                db.put(cfHandle, "kez1".encodeToByteArray(), "valueZ".encodeToByteArray())

                ReadOptions().also {
                    it.setPrefixSameAsStart(true)
                }.use { readOptions ->
                    db.newIterator(cfHandle, readOptions).use { iterator ->
                        assertFalse(iterator.isValid())

                        iterator.seek("key".encodeToByteArray())
                        assertTrue(iterator.isValid())
                        assertContentEquals("key1".encodeToByteArray(), iterator.key())

                        iterator.next()
                        assertTrue(iterator.isValid())
                        assertContentEquals("key2".encodeToByteArray(), iterator.key())

                        iterator.next()
                        assertFalse(iterator.isValid())
                    }

                    db.newIterator(cfHandle, readOptions).use { iterator ->
                        assertFalse(iterator.isValid())

                        iterator.seekForPrev("key4".encodeToByteArray())
                        assertTrue(iterator.isValid())
                        assertContentEquals("key2".encodeToByteArray(), iterator.key())

                        iterator.prev()
                        assertTrue(iterator.isValid())
                        assertContentEquals("key1".encodeToByteArray(), iterator.key())

                        iterator.prev()
                        assertFalse(iterator.isValid())
                    }
                }
            }

            cfOptions.close()
        }
    }
}
