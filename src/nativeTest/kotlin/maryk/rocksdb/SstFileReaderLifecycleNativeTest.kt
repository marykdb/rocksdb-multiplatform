package maryk.rocksdb

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs

class SstFileReaderLifecycleNativeTest {
    @Test
    fun iteratorCreationAndCloseCanRaceWithReaderClose() = runBlocking {
        val path = "${createTestDBFolder("sst-reader-lifecycle")}.sst"
        Options().use { options ->
            EnvOptions().use { env ->
                SstFileWriter(env, options).use { writer ->
                    writer.open(path)
                    writer.put(byteArrayOf(1), byteArrayOf(2))
                    writer.finish()
                }
            }
            ReadOptions().use { reads ->
                repeat(64) {
                    SstFileReader(options).use { reader ->
                        reader.open(path)
                        val existing = List(4) { reader.newIterator(reads) }
                        val start = CompletableDeferred<Unit>()
                        val creating = async(Dispatchers.Default) {
                            start.await()
                            runCatching { reader.newIterator(reads) }
                        }
                        val closingIterator = launch(Dispatchers.Default) {
                            start.await()
                            existing.first().close()
                        }
                        val closingReader = launch(Dispatchers.Default) {
                            start.await()
                            reader.close()
                        }
                        start.complete(Unit)
                        closingReader.join()
                        closingIterator.join()
                        creating.await()
                            .onSuccess { assertFalse(it.isOwningHandle()) }
                            .onFailure { assertIs<IllegalStateException>(it) }
                        existing.forEach { assertFalse(it.isOwningHandle()) }
                    }
                }
            }
        }
    }
}
