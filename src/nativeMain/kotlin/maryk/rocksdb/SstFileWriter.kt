@file:OptIn(UnsafeNumber::class)

package maryk.rocksdb

import cnames.structs.rocksdb_sstfilewriter_t
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.plus
import kotlinx.cinterop.value
import maryk.ByteBuffer
import maryk.DirectByteBuffer
import maryk.asSizeT
import maryk.toCheckedLong
import maryk.usePointer
import maryk.usePointers
import maryk.wrapWithErrorThrower
import rocksdb.rocksdb_sstfilewriter_create
import rocksdb.rocksdb_sstfilewriter_delete
import rocksdb.rocksdb_sstfilewriter_destroy
import rocksdb.rocksdb_sstfilewriter_file_size
import rocksdb.rocksdb_sstfilewriter_finish
import rocksdb.rocksdb_sstfilewriter_merge
import rocksdb.rocksdb_sstfilewriter_open
import rocksdb.rocksdb_sstfilewriter_put

actual class SstFileWriter actual constructor(
    private val envOptions: EnvOptions,
    private val options: Options
) : RocksObject() {
    private var ownedComparator: AbstractComparator? = null
    private var retainedReferences: List<Any> = emptyList()

    internal val native: CPointer<rocksdb_sstfilewriter_t>
    init {
        envOptions.checkOwningHandle()
        options.checkOwningHandle()
        retainedReferences = options.retainedNativeReferences()
        val created = requireNotNull(rocksdb_sstfilewriter_create(envOptions.native, options.native)) {
            "Unable to allocate RocksDB SST file writer"
        }
        try {
            ownedComparator = options.retainComparator()
            native = created
        } catch (throwable: Throwable) {
            rocksdb_sstfilewriter_destroy(created)
            throw throwable
        }
    }

    override fun close() {
        if (tryClose()) {
            rocksdb_sstfilewriter_destroy(native)
            ownedComparator?.closeFromOptions()
            ownedComparator = null
            retainedReferences = emptyList()
            super.close()
        }
    }

    actual fun open(filePath: String) {
        checkOwningHandle()
        memScoped {
            wrapWithErrorThrower { error ->
                rocksdb_sstfilewriter_open(native, filePath.checkedNativePath(), error)
            }
        }
    }

    actual fun put(key: ByteArray, value: ByteArray) {
        usePointers(key, value) { keyPointer, valuePointer ->
            put(keyPointer, key.size, valuePointer, value.size)
        }
    }

    actual fun put(key: ByteBuffer, value: ByteBuffer) {
        require(key is DirectByteBuffer && value is DirectByteBuffer) { "SST writes require direct buffers" }
        put(key.pointer().plus(key.position)!!, key.remaining(), value.pointer().plus(value.position)!!, value.remaining())
        key.position = key.limit
        value.position = value.limit
    }

    actual fun put(key: Slice, value: Slice) = put(key.checkedData(), value.checkedData())

    actual fun put(key: DirectSlice, value: DirectSlice) {
        val keyData = key.data()
        val valueData = value.data()
        put(keyData.pointer(), keyData.capacity, valueData.pointer(), valueData.capacity)
    }

    private fun put(key: CPointer<ByteVar>, keySize: Int, value: CPointer<ByteVar>, valueSize: Int) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb_sstfilewriter_put(native, key, keySize.asSizeT(), value, valueSize.asSizeT(), error)
        }
    }

    actual fun merge(key: ByteArray, value: ByteArray) {
        usePointers(key, value) { keyPointer, valuePointer ->
            merge(keyPointer, key.size, valuePointer, value.size)
        }
    }

    actual fun merge(key: Slice, value: Slice) = merge(key.checkedData(), value.checkedData())

    actual fun merge(key: DirectSlice, value: DirectSlice) {
        val keyData = key.data()
        val valueData = value.data()
        merge(keyData.pointer(), keyData.capacity, valueData.pointer(), valueData.capacity)
    }

    private fun merge(key: CPointer<ByteVar>, keySize: Int, value: CPointer<ByteVar>, valueSize: Int) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb_sstfilewriter_merge(native, key, keySize.asSizeT(), value, valueSize.asSizeT(), error)
        }
    }

    actual fun delete(key: ByteArray) {
        key.usePointer { keyPointer -> delete(keyPointer, key.size) }
    }

    actual fun delete(key: Slice) = delete(key.checkedData())

    actual fun delete(key: DirectSlice) {
        val keyData = key.data()
        delete(keyData.pointer(), keyData.capacity)
    }

    private fun delete(key: CPointer<ByteVar>, keySize: Int) {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb_sstfilewriter_delete(native, key, keySize.asSizeT(), error)
        }
    }

    actual fun finish() {
        checkOwningHandle()
        wrapWithErrorThrower { error ->
            rocksdb_sstfilewriter_finish(native, error)
        }
    }

    actual fun fileSize(): Long {
        checkOwningHandle()
        memScoped {
            val sizeVar = alloc<ULongVar>()
            rocksdb_sstfilewriter_file_size(native, sizeVar.ptr)
            return sizeVar.value.toCheckedLong("SST file writer file size")
        }
    }
}
