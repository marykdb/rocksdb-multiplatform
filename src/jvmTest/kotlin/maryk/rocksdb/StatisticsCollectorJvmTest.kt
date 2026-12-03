package maryk.rocksdb

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StatisticsCollectorJvmTest {
    init {
        loadRocksDBLibrary()
    }

    @Test
    fun collectorCanRestartAfterShutdown() {
        Statistics().use { statistics ->
            val seen = LinkedBlockingQueue<TickerType>()
            val callback = object : StatisticsCollectorCallback {
                override fun tickerCallback(tickerType: TickerType, tickerCount: Long) {
                    if (tickerType == TickerType.BLOCK_CACHE_MISS) seen.add(tickerType)
                }

                override fun histogramCallback(histogramType: HistogramType, histogramData: HistogramData) = Unit
            }
            val collector = StatisticsCollector(listOf(StatsCollectorInput(statistics, callback)), 10_000)
            try {
                repeat(3) {
                    collector.start()
                    assertNotNull(seen.poll(5, TimeUnit.SECONDS))
                    collector.shutDown(5_000)
                }
            } finally {
                collector.shutDown(5_000)
            }
        }
    }

    @Test
    fun collectorCanRestartAfterCallbackFailure() {
        for (intervalMillis in listOf(0, 10_000)) {
            Statistics().use { statistics ->
                val enteredFailingCallback = CountDownLatch(1)
                val resumed = CountDownLatch(1)
                val calls = AtomicInteger()
                val callback = object : StatisticsCollectorCallback {
                    override fun tickerCallback(tickerType: TickerType, tickerCount: Long) {
                        if (calls.getAndIncrement() == 0) {
                            enteredFailingCallback.countDown()
                            throw IllegalStateException("Test callback failure")
                        }
                        resumed.countDown()
                    }

                    override fun histogramCallback(histogramType: HistogramType, histogramData: HistogramData) = Unit
                }
                val collector = StatisticsCollector(listOf(StatsCollectorInput(statistics, callback)), intervalMillis)
                try {
                    collector.start()
                    assertTrue(enteredFailingCallback.await(5, TimeUnit.SECONDS))
                    val restarted = (1..200).any {
                        collector.start()
                        resumed.await(25, TimeUnit.MILLISECONDS)
                    }
                    assertTrue(restarted, "Collection did not restart with interval ${intervalMillis}ms")
                } finally {
                    collector.shutDown(5_000)
                }
            }
        }
    }

    @Test
    fun shutdownStopsCollectionEvenIfCallbackClearsTheInterrupt() {
        Statistics().use { statistics ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val calls = AtomicInteger()
            val callback = object : StatisticsCollectorCallback {
                override fun tickerCallback(tickerType: TickerType, tickerCount: Long) {
                    if (calls.incrementAndGet() == 1) {
                        entered.countDown()
                        try {
                            release.await(5, TimeUnit.SECONDS)
                        } catch (_: InterruptedException) {
                            // Simulate a callback that handles and clears the interrupt.
                        }
                    }
                }

                override fun histogramCallback(histogramType: HistogramType, histogramData: HistogramData) {
                    calls.incrementAndGet()
                }
            }
            val collector = StatisticsCollector(listOf(StatsCollectorInput(statistics, callback)), 0)
            try {
                collector.start()
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                collector.shutDown(5_000)
                assertEquals(1, calls.get())
            } finally {
                release.countDown()
                collector.shutDown(5_000)
            }
        }
    }
}
