package maryk.rocksdb

/**
 * Coordinates write buffer memory usage across column families and instances.
 */
expect class WriteBufferManager : RocksObject {
    constructor(bufferSize: Long, cache: Cache, allowStall: Boolean)

    constructor(bufferSize: Long, cache: Cache)

    constructor(bufferSize: Long, cache: Cache, allowStall: Boolean, flushPolicy: WriteBufferManagerFlushPolicy)

    fun allowStall(): Boolean
    fun flushPolicy(): WriteBufferManagerFlushPolicy
    fun setFlushPolicy(flushPolicy: WriteBufferManagerFlushPolicy)
}
