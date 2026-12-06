package maryk.rocksdb

import maryk.ByteBuffer

/**
 * Iterator over entries in an SST file opened by [SstFileReader].
 */
expect class SstFileReaderIterator : RocksObject, RocksIteratorInterface {
    override fun isValid(): Boolean

    override fun seekToFirst()

    override fun seekToLast()

    override fun seek(target: ByteArray)

    /** Seeks using the buffer's remaining bytes and advances its position to its limit. */
    fun seek(target: ByteBuffer)

    override fun seekForPrev(target: ByteArray)

    /** Seeks backward using the remaining bytes and advances the buffer's position to its limit. */
    fun seekForPrev(target: ByteBuffer)

    override fun next()

    override fun prev()

    override fun status()

    fun key(): ByteArray

    /** Copies into the writable buffer, adjusts its limit, and returns the full key length. */
    fun key(target: ByteBuffer): Int

    fun value(): ByteArray

    /** Copies into the writable buffer, adjusts its limit, and returns the full value length. */
    fun value(target: ByteBuffer): Int
}
