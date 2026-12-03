package maryk.rocksdb

import maryk.ByteBuffer
import maryk.rocksdb.util.ThreadSafeCounter
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.concurrent.AtomicReference

class ComparatorNativeTest {
    init {
        loadRocksDBLibrary()
    }

    @Test
    fun comparatorCallbackExceptionDoesNotEscapeWritePath() {
        val dbPath = createTestDBFolder("ComparatorNativeTest_callback_exception")
        val callbackCount = ThreadSafeCounter()

        Options()
            .setCreateIfMissing(true)
            .setComparator(ThrowingComparator(callbackCount))
            .use { options ->
                openRocksDB(options, dbPath).use { db ->
                    db.put("key-a".encodeToByteArray(), "value-a".encodeToByteArray())
                    db.put("key-b".encodeToByteArray(), "value-b".encodeToByteArray())
                    db.compactRange()
                }
            }

        assertTrue(callbackCount.value() > 0, "Expected RocksDB to invoke the comparator callback")
    }

    @Test
    fun keyBuffersAreOnlyReadableDuringTheCallback() {
        val dbPath = createTestDBFolder("ComparatorNativeTest_buffer_lifetime")
        val comparedKeys = AtomicReference<Pair<ByteBuffer, ByteBuffer>?>(null)
        val comparator = object : AbstractComparator() {
            override fun name() = "BufferLifetimeComparator"

            override fun compare(a: ByteBuffer, b: ByteBuffer): Int {
                val order = a.compareTo(b)
                comparedKeys.value = a to b
                return order
            }
        }
        Options().setCreateIfMissing(true).setComparator(comparator).use { options ->
            openRocksDB(options, dbPath).use { db ->
                db.put(byteArrayOf(1), byteArrayOf(11))
                db.put(byteArrayOf(2), byteArrayOf(22))
            }
        }

        val (first, second) = checkNotNull(comparedKeys.value)
        assertFailsWith<IllegalStateException> { first.array() }
        assertFailsWith<IllegalStateException> { second.array() }
    }
}

private class ThrowingComparator(
    private val callbackCount: ThreadSafeCounter
) : AbstractComparator() {
    override fun name(): String = "ThrowingComparator"

    override fun compare(a: ByteBuffer, b: ByteBuffer): Int {
        callbackCount.increment()
        throw IllegalStateException("comparator failure")
    }
}
