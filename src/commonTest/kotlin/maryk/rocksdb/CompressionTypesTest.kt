package maryk.rocksdb

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CompressionTypesTest {
    @Test
    fun looksUpCompressionByLibraryName() {
        for (compressionType in CompressionType.entries) {
            compressionType.getLibraryName()?.let { name ->
                assertEquals(compressionType, getCompressionType(name))
            }
        }
        assertEquals(CompressionType.NO_COMPRESSION, getCompressionType(null))
        assertEquals(CompressionType.NO_COMPRESSION, getCompressionType("unknown"))
    }

    @Test
    fun recognizesBothEncodingsOfTheDisabledCompressionOption() {
        assertEquals(CompressionType.DISABLE_COMPRESSION_OPTION, getCompressionType(0x7f.toByte()))
        assertEquals(CompressionType.DISABLE_COMPRESSION_OPTION, getCompressionType(0xff.toByte()))
        assertFailsWith<IllegalArgumentException> { getCompressionType(0x7e.toByte()) }
    }
}
