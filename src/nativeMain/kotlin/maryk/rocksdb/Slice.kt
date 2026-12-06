package maryk.rocksdb

actual class Slice : AbstractSlice<ByteArray> {
    override var data: ByteArray

    actual constructor(str: String) : this(str.encodeToByteArray())

    actual constructor(data: ByteArray) : super() {
        this.data = data.copyOf()
    }

    actual constructor(data: ByteArray, offset: Int) : super() {
        this.data = data.copyOfRange(offset, data.size)
    }

    override fun getData(): ByteArray {
        return data.copyOf()
    }

    internal fun checkedData(): ByteArray {
        checkOpen()
        return data
    }

    actual override fun clear() {
        data = ByteArray(0)
    }

    actual override fun removePrefix(n: Int) {
        data = data.copyOfRange(n, data.size)
    }

    override fun size(): Int {
        return data.size
    }

    override fun empty(): Boolean {
        return data.isEmpty()
    }

    @OptIn(ExperimentalStdlibApi::class)
    override fun toString(hex: Boolean): String {
        return if (hex) {
            data.toHexString()
        } else data.decodeToString()
    }

    override operator fun get(offset: Int): Byte {
        return data[offset]
    }
}
