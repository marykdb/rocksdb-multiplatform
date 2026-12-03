package maryk.rocksdb

actual typealias CompressionType = org.rocksdb.CompressionType

actual fun getCompressionType(libraryName: String?) =
    CompressionType.getCompressionType(libraryName)

actual fun getCompressionType(byteIdentifier: Byte): CompressionType =
    if (byteIdentifier == 0xff.toByte()) CompressionType.DISABLE_COMPRESSION_OPTION
    else CompressionType.getCompressionType(byteIdentifier)
