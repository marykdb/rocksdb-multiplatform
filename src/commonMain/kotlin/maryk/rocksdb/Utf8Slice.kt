package maryk.rocksdb

/** Creates a slice from standard UTF-8 bytes on every platform, including for NUL and supplementary characters. */
fun sliceFromUtf8(value: String): Slice = Slice(value.encodeToByteArray())
