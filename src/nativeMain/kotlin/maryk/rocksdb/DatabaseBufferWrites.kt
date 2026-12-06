package maryk.rocksdb

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.CValuesRef
import kotlinx.cinterop.plus
import maryk.ByteBuffer
import maryk.wrapWithErrorThrower

actual fun RocksDB.putFromBuffers(
    writeOptions: WriteOptions,
    key: ByteBuffer,
    value: ByteBuffer,
    columnFamily: ColumnFamilyHandle?,
) = writeFromBuffers(writeOptions, key, value, columnFamily, ::nativePut)

actual fun RocksDB.mergeFromBuffers(
    writeOptions: WriteOptions,
    key: ByteBuffer,
    value: ByteBuffer,
    columnFamily: ColumnFamilyHandle?,
) = writeFromBuffers(writeOptions, key, value, columnFamily, ::nativeMerge)

actual fun RocksDB.deleteFromBuffer(
    writeOptions: WriteOptions,
    key: ByteBuffer,
    columnFamily: ColumnFamilyHandle?,
) = withLifecycleLock {
    checkBufferWriteHandles(writeOptions, columnFamily)
    wrapWithErrorThrower { error ->
        nativeDelete(writeOptions, columnFamily, key.remainingPointer(), key.remaining(), error)
    }
    key.position = key.limit
}

private inline fun RocksDB.writeFromBuffers(
    writeOptions: WriteOptions,
    key: ByteBuffer,
    value: ByteBuffer,
    columnFamily: ColumnFamilyHandle?,
    crossinline write: (WriteOptions, ColumnFamilyHandle?, CPointer<ByteVar>, Int, CPointer<ByteVar>, Int, CValuesRef<CPointerVar<ByteVar>>) -> Unit,
) = withLifecycleLock {
    checkBufferWriteHandles(writeOptions, columnFamily)
    wrapWithErrorThrower { error ->
        write(writeOptions, columnFamily, key.remainingPointer(), key.remaining(), value.remainingPointer(), value.remaining(), error)
    }
    key.position = key.limit
    value.position = value.limit
}

private fun RocksDB.checkBufferWriteHandles(writeOptions: WriteOptions, columnFamily: ColumnFamilyHandle?) {
    checkOwningHandle()
    writeOptions.checkOwningHandle()
    columnFamily?.let(::checkOpenColumnFamily)
}

internal fun ByteBuffer.remainingPointer(): CPointer<ByteVar> = checkNotNull(pointer() + position)
