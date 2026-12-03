package maryk.rocksdb

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import maryk.rocksdb.util.ThreadSafeCounter
import maryk.rocksdb.util.createTestDBFolder
import maryk.rocksdb.util.sleepMillis

class StatisticsCollectorTest {
    init {
        loadRocksDBLibrary()
    }

    private fun createTestFolder() = createTestDBFolder("StatisticsCollectorTest")

    @Test
    fun exposesAllMetricsInBundledRocksJava() {
        assertEquals(255, TickerType.entries.count { it != TickerType.TICKER_ENUM_MAX })
        assertEquals(78, HistogramType.entries.count { it != HistogramType.HISTOGRAM_ENUM_MAX })
    }

    @Test
    fun callbackCanStopItsOwnCollector() {
        Statistics().use { statistics ->
            Options().setStatistics(statistics).use {
                val stopped = ThreadSafeCounter()
                val calls = ThreadSafeCounter()
                lateinit var collector: StatisticsCollector
                val callback = object : StatisticsCollectorCallback {
                    override fun tickerCallback(tickerType: TickerType, tickerCount: Long) {
                        calls.increment()
                        collector.shutDown(15_000)
                        stopped.increment()
                    }

                    override fun histogramCallback(histogramType: HistogramType, histogramData: HistogramData) {
                        calls.increment()
                    }
                }
                collector = StatisticsCollector(listOf(StatsCollectorInput(statistics, callback)), 1)
                try {
                    collector.start()
                    val timer = TimeSource.Monotonic.markNow()
                    while (stopped.value() == 0 && timer.elapsedNow() < 5.seconds) sleepMillis(20)
                    assertEquals(1, stopped.value(), "Self-shutdown should let the callback return")
                    assertEquals(1, calls.value())
                } finally {
                    collector.shutDown(5_000)
                }
            }
        }
    }

    @Test
    fun statisticsCollectorDeliversCallbacks() {
        val dbPath = createTestFolder()
        Statistics().use { statistics ->
            statistics.setStatsLevel(StatsLevel.ALL)

            Options().setCreateIfMissing(true).use { options ->
                options.setStatistics(statistics)

                openRocksDB(options, dbPath).use { db ->
                    val walPrecreateCallbacks = ThreadSafeCounter()
                    val asyncReadCallbacks = ThreadSafeCounter()

                    val callback = object : StatisticsCollectorCallback {
                        override fun tickerCallback(tickerType: TickerType, tickerCount: Long) {
                            if (tickerType == TickerType.WAL_PRECREATE_HIT) walPrecreateCallbacks.increment()
                        }

                        override fun histogramCallback(
                            histogramType: HistogramType,
                            histogramData: HistogramData
                        ) {
                            if (histogramType == HistogramType.IO_DISPATCHER_ASYNC_READ_PREFETCH_LEAD_MICROS) {
                                asyncReadCallbacks.increment()
                            }
                        }
                    }

                    val collector = StatisticsCollector(
                        listOf(StatsCollectorInput(statistics, callback)),
                        100
                    )
                    collector.start()

                    repeat(10) { index ->
                        val key = "stats-key-$index".encodeToByteArray()
                        val value = ByteArray(32) { index.toByte() }
                        db.put(key, value)
                        db.get(key)
                    }

                    val timeout = 5.seconds
                    val timer = TimeSource.Monotonic.markNow()
                    while ((walPrecreateCallbacks.value() == 0 || asyncReadCallbacks.value() == 0) &&
                        timer.elapsedNow() < timeout
                    ) {
                        sleepMillis(50)
                    }

                    collector.shutDown(1_000)

                    assertTrue(walPrecreateCallbacks.value() > 0, "WAL precreation ticker callbacks should be invoked")
                    assertTrue(asyncReadCallbacks.value() > 0, "Async read prefetch histogram callbacks should be invoked")
                }
            }
        }
    }
}
