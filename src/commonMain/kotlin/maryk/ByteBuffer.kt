package maryk

expect abstract class ByteBuffer : Buffer {
    final override fun array(): ByteArray
    fun put(src: ByteArray): ByteBuffer
    fun put(src: ByteArray, offset: Int, length: Int): ByteBuffer
    abstract operator fun get(index: Int): Byte
    operator fun get(dst: ByteArray, offset: Int, length: Int): ByteBuffer
    operator fun get(dst: ByteArray): ByteBuffer
    abstract fun put(index: Int, byte: Byte): ByteBuffer
    abstract fun getInt(): Int
}

internal expect fun duplicateByteBuffer(byteBuffer: ByteBuffer, memSafeByteBuffer: (buffer: ByteBuffer) -> Unit)

/** Allocates a writable buffer for use inside the callback. */
expect fun allocateByteBuffer(capacity: Int, memSafeByteBuffer: (buffer: ByteBuffer) -> Unit)

/** Allocates a writable direct buffer for use inside the callback. */
expect fun allocateDirectByteBuffer(capacity: Int, memSafeByteBuffer: (buffer: ByteBuffer) -> Unit)

/** Wraps [bytes] as a writable buffer for use inside the callback. */
expect fun wrapByteBuffer(bytes: ByteArray, memSafeByteBuffer: (buffer: ByteBuffer) -> Unit)

// because of java 1.8 and java 9 incompatibilities and Android using 1.8 interface, these two methods are needed
/** Sets the limit to the current position and resets the position to zero. */
expect fun ByteBuffer.flip()

/** Sets the limit and moves the position down if it exceeds the new limit. */
expect fun ByteBuffer.limit(newLimit: Int)

/** Moves the position within the current limit. */
expect fun ByteBuffer.position(newPosition: Int)
