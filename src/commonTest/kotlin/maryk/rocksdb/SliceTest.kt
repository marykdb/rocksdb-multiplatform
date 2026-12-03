package maryk.rocksdb

import maryk.assertContentEquals
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SliceTest {
    init {
        loadRocksDBLibrary()
    }

    @Test
    fun slice() {
        Slice("testSlice").use { slice ->
            assertFalse(slice.empty())
            assertEquals(9, slice.size())
            assertContentEquals("testSlice".encodeToByteArray(), slice.data())
        }

        Slice("otherSlice".encodeToByteArray()).use { otherSlice ->
            assertContentEquals("otherSlice".encodeToByteArray(), otherSlice.data())
        }

        Slice(
            "otherSlice".encodeToByteArray(),
            5
        ).use { thirdSlice ->
            assertContentEquals("Slice".encodeToByteArray(), thirdSlice.data())
        }
    }

    @Test
    fun utf8SliceUsesTheSameBytesAsUnicodeDatabaseKeys() {
        val path = createTestDBFolder("SliceTest_utf8_bound")
        val keys = listOf("A", "😀", "🙂", "🙃")
        openRocksDB(path).use { db ->
            for (key in keys) db.put(key.encodeToByteArray(), byteArrayOf(1))
            sliceFromUtf8("🙂").use { bound ->
                ReadOptions().setIterateUpperBound(bound).use { options ->
                    db.newIterator(options).use { iterator ->
                        val seen = mutableListOf<String>()
                        iterator.seekToFirst()
                        while (iterator.isValid()) {
                            seen += iterator.key().decodeToString()
                            iterator.next()
                        }
                        iterator.status()
                        assertEquals(keys.take(2), seen)
                    }
                }
            }
        }
        sliceFromUtf8("é\u0000🙂").use { slice ->
            assertContentEquals("é\u0000🙂".encodeToByteArray(), slice.data())
        }
    }

    @Test
    fun sliceClear() {
        Slice("abc").use { slice ->
            assertEquals("abc", slice.toString())
            slice.clear()
            assertTrue(slice.toString().isEmpty())
            slice.clear()  // make sure we don't double-free
        }
    }

    @Test
    fun sliceOwnsACopyOfItsBytes() {
        val source = byteArrayOf(1, 0, -1)
        Slice(source).use { slice ->
            source[0] = 2
            slice.data()[2] = 3

            assertContentEquals(byteArrayOf(1, 0, -1), slice.data())
        }
    }

    @Test
    fun sliceRemovePrefix() {
        Slice("abc").use { slice ->
            assertEquals("abc", slice.toString())
            slice.removePrefix(1)
            assertEquals("bc", slice.toString())
        }
    }

    @Test
    fun directSliceUtf8StringUsesByteLength() {
        DirectSlice("é").use { slice ->
            assertEquals("é".encodeToByteArray().size, slice.size())
            assertEquals("é", slice.toString())
        }
    }

    @Test
    fun directSliceRemoveFullPrefix() {
        DirectSlice("abc").use { slice ->
            slice.removePrefix(3)
            assertTrue(slice.empty())
            assertEquals("", slice.toString())
        }
    }

    @Test
    fun sliceEquals() {
        Slice("abc").use { slice ->
            Slice("abc").use { slice2 ->
                assertEquals(slice, slice2)
                assertEquals(slice.hashCode(), slice2.hashCode())
            }
        }
    }

    @Test
    fun sliceStartWith() {
        Slice("matchpoint").use { slice ->
            Slice("mat").use { match ->
                Slice("nomatch").use { noMatch ->
                    assertTrue(slice.startsWith(match))
                    assertFalse(slice.startsWith(noMatch))
                }
            }
        }
    }

    @Test
    fun sliceToString() {
        Slice("stringTest").use { slice ->
            assertEquals("stringTest", slice.toString())
            assertNotEquals("", slice.toString(true))
        }
    }
}
