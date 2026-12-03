package maryk

import maryk.rocksdb.DirectSlice
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ByteBufferLifetimeNativeTest {
    @Test
    fun duplicateLivesAsLongAsItsBackingBuffer() {
        lateinit var wrapped: ByteBuffer
        lateinit var duplicate: ByteBuffer
        wrapByteBuffer(byteArrayOf(1, 2)) { buffer ->
            wrapped = buffer
            duplicateByteBuffer(buffer) { duplicate = it }
            duplicate.put(1, 3)
            assertEquals(3.toByte(), buffer[1])
        }

        assertFailsWith<IllegalStateException> { wrapped.array() }
        assertFailsWith<IllegalStateException> { duplicate[0] }
    }

    @Test
    fun failedAllocationCallbackInvalidatesItsBuffer() {
        lateinit var allocated: ByteBuffer
        assertFailsWith<IllegalArgumentException> {
            allocateDirectByteBuffer(4) { buffer ->
                allocated = buffer
                throw IllegalArgumentException("callback failure")
            }
        }

        assertFailsWith<IllegalStateException> { allocated.getInt() }
        assertEquals(0, allocated.position())
    }

    @Test
    fun removingPrefixPreservesViewsUntilSliceIsClearedOrClosed() {
        lateinit var empty: ByteBuffer
        DirectSlice("abcd").use { slice ->
            val original = slice.data()
            slice.removePrefix(1)
            val suffix = slice.data()
            assertContentEquals("abcd".encodeToByteArray(), original.array())
            assertContentEquals("bcd".encodeToByteArray(), suffix.array())

            slice.clear()
            assertFailsWith<IllegalStateException> { original.array() }
            assertFailsWith<IllegalStateException> { suffix[0] }
            empty = slice.data()
            assertContentEquals(byteArrayOf(), empty.array())
        }
        assertFailsWith<IllegalStateException> { empty.array() }
    }
}
