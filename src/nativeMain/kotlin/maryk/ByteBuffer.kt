@file:OptIn(UnsafeNumber::class)

package maryk

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.set
import kotlinx.cinterop.usePinned
import maryk.asSizeT
import platform.posix.memmove
import kotlin.concurrent.Volatile

private val MAX_BYTE = 0b1111_1111.toUByte()

private fun CPointer<ByteVar>.offsetBy(bytes: Int): CPointer<ByteVar> =
    requireNotNull(plus(bytes)) { "pointer offset produced a null pointer" }

actual abstract class ByteBuffer(
    private val nativePointer: CPointer<ByteVar>,
    capacity: Int
) : Buffer(capacity, capacity) {
    internal var lifetime: BufferLifetime? = null
        private set

    internal constructor(pointer: CPointer<ByteVar>, capacity: Int, lifetime: BufferLifetime?) : this(pointer, capacity) {
        this.lifetime = lifetime
    }

    internal fun pointer(): CPointer<ByteVar> {
        lifetime?.checkOpen()
        return nativePointer
    }

    internal fun checkIndex(index: Int) {
        if (index < 0 || index >= limit) {
            throw IndexOutOfBoundsException("Index $index out of bounds for buffer limit $limit")
        }
    }

    actual final override fun array(): ByteArray {
        return pointer().readBytes(capacity)
    }

    internal fun copyRemainingBytes(): ByteArray =
        pointer().offsetBy(position).readBytes(remaining())

    actual fun put(src: ByteArray): ByteBuffer {
        return put(src, 0, src.size)
    }

    actual fun put(src: ByteArray, offset: Int, length: Int): ByteBuffer {
        if (offset < 0 || length < 0 || length > src.size - offset) {
            throw IndexOutOfBoundsException("offset=$offset, length=$length, source size=${src.size}")
        }
        if (length > remaining()) {
            throw IndexOutOfBoundsException("length=$length, remaining=${remaining()}")
        }
        if (length > 0) {
            src.usePinned { pinned ->
                memmove(pointer().offsetBy(position), pinned.addressOf(offset), length.asSizeT())
            }
            position += length
        }
        return this
    }

    actual operator fun get(dst: ByteArray): ByteBuffer {
        return this[dst, 0, dst.size]
    }

    actual operator fun get(dst: ByteArray, offset: Int, length: Int): ByteBuffer {
        if (offset < 0 || length < 0 || length > dst.size - offset) {
            throw IndexOutOfBoundsException("offset=$offset, length=$length, destination size=${dst.size}")
        }
        if (length > remaining()) {
            throw IndexOutOfBoundsException("length=$length, remaining=${remaining()}")
        }
        if (length > 0) {
            dst.usePinned { pinned ->
                memmove(pinned.addressOf(offset), pointer().offsetBy(position), length.asSizeT())
            }
            position += length
        }
        return this
    }

    actual abstract fun put(index: Int, byte: Byte): ByteBuffer

    fun compareTo(other: ByteBuffer): Int {
        val firstPointer = pointer()
        val secondPointer = other.pointer()
        for (it in 0 until minOf(this.capacity, other.capacity)) {
            val a = firstPointer[it].toUByte() and MAX_BYTE
            val b = secondPointer[it].toUByte() and MAX_BYTE
            if (a != b) {
                return a.toInt() - b.toInt()
            }
        }
        return this.capacity - other.capacity
    }

    actual abstract operator fun get(index: Int): Byte

    actual abstract fun getInt(): Int

    internal fun readInt(): Int {
        if (remaining() < 4) {
            throw IllegalStateException("Not enough bytes left for int")
        }
        val pointer = pointer()
        var int = pointer[position++].toInt() and 0xFF
        for (it in 1 until 4) {
            int = int shl 8
            int = int xor (pointer[position++].toInt() and 0xFF)
        }
        return int
    }
}

class DirectByteBuffer internal constructor(
    nativePointer: CPointer<ByteVar>,
    capacity: Int,
    lifetime: BufferLifetime? = null,
) : ByteBuffer(nativePointer, capacity, lifetime) {
    override fun get(index: Int): Byte {
        checkIndex(index)
        return pointer()[index]
    }

    override fun getInt() = readInt()

    override fun put(index: Int, byte: Byte): ByteBuffer {
        checkIndex(index)
        pointer()[index] = byte
        return this
    }
}

class HeapByteBuffer internal constructor(
    nativePointer: CPointer<ByteVar>,
    capacity: Int,
    lifetime: BufferLifetime? = null,
) : ByteBuffer(nativePointer, capacity, lifetime) {
    override fun get(index: Int): Byte {
        checkIndex(index)
        return pointer()[index]
    }

    override fun getInt() = readInt()

    override fun put(index: Int, byte: Byte): ByteBuffer {
        checkIndex(index)
        pointer()[index] = byte
        return this
    }
}

internal class BufferLifetime {
    @Volatile
    private var open = true

    fun checkOpen() {
        check(open) { "The backing storage for this ByteBuffer is no longer available." }
    }

    fun close() {
        open = false
    }
}

internal inline fun <T> withBufferLifetime(block: (BufferLifetime) -> T): T {
    val lifetime = BufferLifetime()
    try {
        return block(lifetime)
    } finally {
        lifetime.close()
    }
}

actual fun duplicateByteBuffer(byteBuffer: ByteBuffer, memSafeByteBuffer: (buffer: ByteBuffer) -> Unit) {
    val duplicate = if (byteBuffer is DirectByteBuffer) {
        DirectByteBuffer(byteBuffer.pointer(), byteBuffer.capacity, byteBuffer.lifetime)
    } else {
        HeapByteBuffer(byteBuffer.pointer(), byteBuffer.capacity, byteBuffer.lifetime)
    }
    duplicate.limit = byteBuffer.limit
    duplicate.position = byteBuffer.position
    memSafeByteBuffer(duplicate)
}

actual fun allocateByteBuffer(capacity: Int, memSafeByteBuffer: (buffer: ByteBuffer) -> Unit) {
    require(capacity >= 0) { "capacity must be non-negative" }
    withAllocatedBuffer(capacity, memSafeByteBuffer, ::HeapByteBuffer)
}

actual fun allocateDirectByteBuffer(capacity: Int, memSafeByteBuffer: (buffer: ByteBuffer) -> Unit) {
    require(capacity >= 0) { "capacity must be non-negative" }
    withAllocatedBuffer(capacity, memSafeByteBuffer, ::DirectByteBuffer)
}

private fun withAllocatedBuffer(
    capacity: Int,
    callback: (ByteBuffer) -> Unit,
    createBuffer: (CPointer<ByteVar>, Int, BufferLifetime) -> ByteBuffer,
) = memScoped {
    val pointer = allocArray<ByteVar>(maxOf(1, capacity))
    withBufferLifetime { lifetime ->
        callback(createBuffer(pointer, capacity, lifetime))
    }
}

actual fun wrapByteBuffer(bytes: ByteArray, memSafeByteBuffer: (buffer: ByteBuffer) -> Unit) {
    if (bytes.isEmpty()) {
        allocateByteBuffer(0, memSafeByteBuffer)
    } else {
        bytes.usePinned { pinned ->
            withBufferLifetime { lifetime ->
                memSafeByteBuffer(HeapByteBuffer(pinned.addressOf(0), bytes.size, lifetime))
            }
        }
    }
}

actual fun ByteBuffer.flip() {
    this.flip()
}

actual fun ByteBuffer.limit(newLimit: Int) {
    this.limit(newLimit)
}

actual fun ByteBuffer.position(newPosition: Int) {
    require(newPosition in 0..limit) { "Position must be between zero and the limit." }
    position = newPosition
}
