package maryk.rocksdb

actual class WriteBufferManager : org.rocksdb.WriteBufferManager {
    actual constructor(bufferSize: Long, cache: Cache, allowStall: Boolean) :
        super(bufferSize, cache, allowStall)

    actual constructor(bufferSize: Long, cache: Cache) :
        super(bufferSize, cache)

    actual constructor(bufferSize: Long, cache: Cache, allowStall: Boolean, flushPolicy: WriteBufferManagerFlushPolicy) :
        super(bufferSize, cache, allowStall, flushPolicy)

    actual override fun allowStall(): Boolean = super.allowStall()

    actual override fun flushPolicy(): WriteBufferManagerFlushPolicy = super.flushPolicy()

    actual override fun setFlushPolicy(flushPolicy: WriteBufferManagerFlushPolicy) = super.setFlushPolicy(flushPolicy)
}
