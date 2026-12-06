package maryk.rocksdb

import maryk.ByteBuffer

/**
 * Helper to build external SST files for ingestion.
 */
expect class SstFileWriter(envOptions: EnvOptions, options: Options) : RocksObject {
    fun open(filePath: String)

    fun put(key: ByteArray, value: ByteArray)

    /** Writes the remaining bytes from two direct buffers and consumes them on success. */
    fun put(key: ByteBuffer, value: ByteBuffer)

    /** Writes the contents of the open slices. */
    fun put(key: Slice, value: Slice)

    /** Writes the contents of the open slices. */
    fun put(key: DirectSlice, value: DirectSlice)

    fun merge(key: ByteArray, value: ByteArray)

    /** Adds a merge operand using the contents of the open slices. */
    fun merge(key: Slice, value: Slice)

    /** Adds a merge operand using the contents of the open slices. */
    fun merge(key: DirectSlice, value: DirectSlice)

    fun delete(key: ByteArray)

    /** Adds a deletion for the key in the open slice. */
    fun delete(key: Slice)

    /** Adds a deletion for the key in the open slice. */
    fun delete(key: DirectSlice)

    fun finish()

    fun fileSize(): Long
}
