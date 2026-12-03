package maryk.rocksdb

import maryk.assertContentEquals
import maryk.limit
import maryk.rocksdb.util.BytewiseComparator
import maryk.rocksdb.util.IntComparator
import maryk.rocksdb.util.ReverseBytewiseComparator
import maryk.rocksdb.util.createTestDBFolder
import maryk.wrapByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ComparatorTest {
    init {
        loadRocksDBLibrary()
    }

    private fun createTestFolder() = createTestDBFolder("ComparatorTest")

    @Test
    fun builtinForwardComparator() {
        Options().apply {
            setCreateIfMissing(true)
            setComparator(BuiltinComparator.BYTEWISE_COMPARATOR)
        }.use { options ->
            openRocksDB(
                options,
                createTestFolder()
            ).use { rocksDb ->
                rocksDb.put("abc1".encodeToByteArray(), "abc1".encodeToByteArray())
                rocksDb.put("abc2".encodeToByteArray(), "abc2".encodeToByteArray())
                rocksDb.put("abc3".encodeToByteArray(), "abc3".encodeToByteArray())

                rocksDb.newIterator().use { rocksIterator ->
                    // Iterate over keys using a iterator
                    rocksIterator.seekToFirst()
                    assertTrue(rocksIterator.isValid())
                    assertContentEquals("abc1".encodeToByteArray(), rocksIterator.key())
                    assertContentEquals("abc1".encodeToByteArray(), rocksIterator.value())
                    rocksIterator.next()
                    assertTrue(rocksIterator.isValid())
                    assertContentEquals("abc2".encodeToByteArray(), rocksIterator.key())
                    assertContentEquals("abc2".encodeToByteArray(), rocksIterator.value())
                    rocksIterator.next()
                    assertTrue(rocksIterator.isValid())
                    assertContentEquals("abc3".encodeToByteArray(), rocksIterator.key())
                    assertContentEquals("abc3".encodeToByteArray(), rocksIterator.value())
                    rocksIterator.next()
                    assertFalse(rocksIterator.isValid())
                    // Get last one
                    rocksIterator.seekToLast()
                    assertTrue(rocksIterator.isValid())
                    assertContentEquals("abc3".encodeToByteArray(), rocksIterator.key())
                    assertContentEquals("abc3".encodeToByteArray(), rocksIterator.value())
                    // Seek for abc
                    rocksIterator.seek("abc".encodeToByteArray())
                    assertTrue(rocksIterator.isValid())
                    assertContentEquals("abc1".encodeToByteArray(), rocksIterator.key())
                    assertContentEquals("abc1".encodeToByteArray(), rocksIterator.value())
                }
            }
        }
    }

    @Test
    fun builtinReverseComparator() {
        Options().apply {
            setCreateIfMissing(true)
            setComparator(BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR)
        }.use { options ->
            openRocksDB(
                options,
                createTestFolder()
            ).use { rocksDb ->

                rocksDb.put("abc1".encodeToByteArray(), "abc1".encodeToByteArray())
                rocksDb.put("abc2".encodeToByteArray(), "abc2".encodeToByteArray())
                rocksDb.put("abc3".encodeToByteArray(), "abc3".encodeToByteArray())

                rocksDb.newIterator().use { rocksIterator ->
                    // Iterate over keys using a iterator
                    rocksIterator.seekToFirst()
                    assertTrue(rocksIterator.isValid())
                    assertContentEquals("abc3".encodeToByteArray(), rocksIterator.key())
                    assertContentEquals("abc3".encodeToByteArray(), rocksIterator.value())
                    rocksIterator.next()
                    assertTrue(rocksIterator.isValid())
                    assertContentEquals("abc2".encodeToByteArray(), rocksIterator.key())
                    assertContentEquals("abc2".encodeToByteArray(), rocksIterator.value())
                    rocksIterator.next()
                    assertTrue(rocksIterator.isValid())
                    assertContentEquals("abc1".encodeToByteArray(), rocksIterator.key())
                    assertContentEquals("abc1".encodeToByteArray(), rocksIterator.value())
                    rocksIterator.next()
                    assertFalse(rocksIterator.isValid())
                    // Get last one
                    rocksIterator.seekToLast()
                    assertTrue(rocksIterator.isValid())
                    assertContentEquals("abc1".encodeToByteArray(), rocksIterator.key())
                    assertContentEquals("abc1".encodeToByteArray(), rocksIterator.value())
                    // Will be invalid because abc is after abc1
                    rocksIterator.seek("abc".encodeToByteArray())
                    assertFalse(rocksIterator.isValid())
                    // Will be abc3 because the next one after abc999 is abc3
                    rocksIterator.seek("abc999".encodeToByteArray())
                    assertContentEquals("abc3".encodeToByteArray(), rocksIterator.key())
                    assertContentEquals("abc3".encodeToByteArray(), rocksIterator.value())
                }
            }
        }
    }

    @Test
    fun builtinComparatorEnum() {
        assertEquals(0, BuiltinComparator.BYTEWISE_COMPARATOR.ordinal)
        assertEquals(1, BuiltinComparator.REVERSE_BYTEWISE_COMPARATOR.ordinal)
        assertEquals(2, BuiltinComparator.entries.size)
        assertEquals(BuiltinComparator.BYTEWISE_COMPARATOR, BuiltinComparator.valueOf("BYTEWISE_COMPARATOR"))
    }

    @Test
    fun customBytewiseComparatorsUseTheRemainingBytes() {
        wrapByteBuffer(byteArrayOf(0, 1, -1)) { first ->
            wrapByteBuffer(byteArrayOf(99, 0, 1, 4, 99)) { second ->
                first[ByteArray(1)]
                second[ByteArray(2)]
                second.limit(4)

                assertTrue(BytewiseComparator.compare(first, second) > 0)
                ReverseBytewiseComparator(null).use { comparator ->
                    assertTrue(comparator.compare(first, second) < 0)
                }
                assertEquals(1, first.position())
                assertEquals(2, second.position())
            }
        }
    }

    @Test
    fun forwardSeparatorAndSuccessorKeepBytesBeforeThePosition() {
        val startBytes = byteArrayOf(99, 1, 2, 4)
        BytewiseComparator(null).use { comparator ->
            wrapByteBuffer(startBytes) { start ->
                wrapByteBuffer(byteArrayOf(0, 0, 1, 4)) { limit ->
                    start[ByteArray(1)]
                    limit[ByteArray(2)]

                    comparator.findShortestSeparator(start, limit)

                    assertEquals(1, start.position())
                    assertEquals(2, start.remaining())
                    assertContentEquals(byteArrayOf(99, 1, 3, 4), startBytes)

                    comparator.findShortSuccessor(start)

                    assertEquals(1, start.position())
                    assertEquals(1, start.remaining())
                    assertContentEquals(byteArrayOf(99, 2, 3, 4), startBytes)
                }
            }
        }
    }

    @Test
    fun reverseSeparatorUsesDifferentStartAndLimitPositions() {
        wrapByteBuffer(byteArrayOf(0, 1, 4, 9)) { start ->
            wrapByteBuffer(byteArrayOf(99, 99, 1, 2)) { limit ->
                start[ByteArray(1)]
                limit[ByteArray(2)]
                ReverseBytewiseComparator(null).use { comparator ->
                    comparator.findShortestSeparator(start, limit)

                    assertEquals(1, start.position())
                    assertEquals(2, start.remaining())
                    assertEquals(4.toByte(), start[2])
                    assertTrue(comparator.compare(start, limit) < 0)
                }
            }
        }
    }

    @Test
    fun customIntComparatorOpensADatabaseWithDefaultOptions() {
        val negative = byteArrayOf(-1, -1, -1, -1)
        val positive = byteArrayOf(0, 0, 0, 1)
        IntComparator(null).use { comparator ->
            Options().setCreateIfMissing(true).setComparator(comparator).use { options ->
                openRocksDB(options, createTestFolder()).use { db ->
                    db.put(positive, byteArrayOf(1))
                    db.put(negative, byteArrayOf(2))
                    db.newIterator().use { iterator ->
                        iterator.seekToFirst()
                        assertContentEquals(negative, iterator.key())
                        iterator.next()
                        assertContentEquals(positive, iterator.key())
                    }
                }
            }
        }
    }
}
