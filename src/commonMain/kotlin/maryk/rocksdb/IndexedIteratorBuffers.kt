package maryk.rocksdb

import maryk.ByteBuffer

/** Seeks using the remaining bytes of [target]. Consumes those bytes on success. */
fun WBWIRocksIterator.seekFromBuffer(target: ByteBuffer) {
    seek(target.copyRemaining())
    target.consumeRemaining()
}

/** Seeks backward using the remaining bytes of [target]. Consumes those bytes on success. */
fun WBWIRocksIterator.seekForPrevFromBuffer(target: ByteBuffer) {
    seekForPrev(target.copyRemaining())
    target.consumeRemaining()
}
