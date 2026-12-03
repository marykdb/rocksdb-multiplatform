@file:OptIn(UnsafeNumber::class)

package maryk.rocksdb

import kotlinx.cinterop.Arena
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.allocArrayOf
import kotlinx.cinterop.get
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.plus
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import maryk.BufferLifetime
import maryk.ByteBuffer
import maryk.DirectByteBuffer
import maryk.asSizeT
import maryk.toByteArray
import platform.posix.memcpy

actual class DirectSlice() : AbstractSlice<ByteBuffer>() {
    private val scope = Arena()
    private var scopeCleared = false
    private var lifetime = BufferLifetime()
    override var data: ByteBuffer = DirectByteBuffer(emptyByte.ptr, 0, lifetime)

    override fun disposeInternal() {
        clearScope()
        super.disposeInternal()
    }

    private fun clearScope() {
        lifetime.close()
        if (!scopeCleared) {
            scope.clear()
            scopeCleared = true
        }
    }

    actual constructor(str: String) : this() {
        val bytes = str.encodeToByteArray()
        if (bytes.isNotEmpty()) {
            data = DirectByteBuffer(scope.allocArrayOf(bytes), bytes.size, lifetime)
        }
    }

    actual constructor(data: ByteBuffer) : this(data, data.capacity)

    actual constructor(data: ByteBuffer, length: Int) : this() {
        require(data is DirectByteBuffer) { "DirectSlice requires a direct ByteBuffer" }
        require(length >= 0) { "length must be non-negative" }
        require(length <= data.capacity) { "length must not exceed buffer capacity" }
        if (length > 0) {
            val source = data.pointer()
            val pointer: CPointer<ByteVar> = scope.allocArray(length)
            memcpy(pointer, source, length.asSizeT())
            this.data = DirectByteBuffer(pointer, length, lifetime)
        }
    }

    override fun getData(): ByteBuffer {
        checkOpen()
        return DirectByteBuffer(data.pointer(), data.capacity, data.lifetime)
    }

    actual override operator fun get(offset: Int): Byte {
        checkOpen()
        return data[offset]
    }

    actual override fun clear() {
        checkOpen()
        clearScope()
        lifetime = BufferLifetime()
        data = DirectByteBuffer(emptyByte.ptr, 0, lifetime)
    }

    actual override fun removePrefix(n: Int) {
        checkOpen()
        require(n >= 0) { "prefix length must be non-negative" }
        require(n <= data.capacity) { "prefix length must not exceed slice length" }
        data = DirectByteBuffer(data.pointer().plus(n)!!, data.capacity - n, data.lifetime)
    }

    override fun size(): Int {
        checkOpen()
        return data.capacity
    }

    override fun empty(): Boolean {
        checkOpen()
        return data.capacity == 0
    }

    @OptIn(ExperimentalStdlibApi::class, UnsafeNumber::class)
    override fun toString(hex: Boolean): String {
        checkOpen()
        val pointer = data.pointer()
        return if (hex) {
            pointer.toByteArray(data.capacity.asSizeT()).toHexString()
        } else {
            val length = pointer.lengthUntilNullByte(data.capacity)
            pointer.readBytes(length).decodeToString()
        }
    }
}
private val emptyByte = nativeHeap.alloc<ByteVar>()
actual val DirectSliceNone = DirectSlice()

private fun CPointer<ByteVar>.lengthUntilNullByte(maxLength: Int): Int {
    for (index in 0 until maxLength) {
        if (this[index] == 0.toByte()) {
            return index
        }
    }
    return maxLength
}
