package maryk.rocksdb

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import maryk.rocksdb.util.ThreadSafeCounter
import maryk.rocksdb.util.createTestDBFolder
import maryk.rocksdb.util.sleepMillis

class StatisticsCollectorNativeTest {
    init {
        loadRocksDBLibrary()
    }

    @Test
    fun statisticsQueriesRejectNonMetricSentinels() {
        Statistics().use { statistics ->
            Options().setStatistics(statistics).use {
                assertFailsWith<IllegalArgumentException> { statistics.getTickerCount(TickerType.TICKER_ENUM_MAX) }
                assertFailsWith<IllegalArgumentException> { statistics.getAndResetTickerCount(TickerType.TICKER_ENUM_MAX) }
                assertFailsWith<IllegalArgumentException> { statistics.getHistogramData(HistogramType.HISTOGRAM_ENUM_MAX) }
                assertFailsWith<IllegalArgumentException> { statistics.getHistogramString(HistogramType.HISTOGRAM_ENUM_MAX) }
                assertEquals(0L, statistics.getTickerCount(TickerType.NUMBER_KEYS_WRITTEN))
            }
        }
    }

    @Test
    fun collectorCanRestartAfterCallbackFailure() = runBlocking {
        Statistics().use { statistics ->
            Options().setStatistics(statistics).use {
                val enteredFailingCallback = CompletableDeferred<Unit>()
                val resumed = CompletableDeferred<Unit>()
                val callback = object : StatisticsCollectorCallback {
                    override fun tickerCallback(tickerType: TickerType, tickerCount: Long) {
                        if (enteredFailingCallback.complete(Unit)) throw IllegalStateException("Test callback failure")
                        resumed.complete(Unit)
                    }

                    override fun histogramCallback(histogramType: HistogramType, histogramData: HistogramData) = Unit
                }
                val collector = StatisticsCollector(listOf(StatsCollectorInput(statistics, callback)), 10_000)
                try {
                    collector.start()
                    withTimeout(5_000) {
                        enteredFailingCallback.await()
                        while (!resumed.isCompleted) {
                            collector.start()
                            delay(25)
                        }
                    }
                } finally {
                    collector.shutDown(5_000)
                }
            }
        }
    }

    @OptIn(ExperimentalAtomicApi::class)
    @Test
    fun cancelledCollectorDoesNotStopItsSuccessor() = runBlocking {
        Statistics().use { statistics ->
            Options().setStatistics(statistics).use {
                val calls = AtomicInt(0)
                val oldStarted = CompletableDeferred<Unit>()
                val releaseOld = CompletableDeferred<Unit>()
                val newStarted = CompletableDeferred<Unit>()
                val releaseNew = CompletableDeferred<Unit>()
                val newContinues = CompletableDeferred<Unit>()
                val callback = object : StatisticsCollectorCallback {
                    override fun tickerCallback(tickerType: TickerType, tickerCount: Long) {
                        if (tickerType != TickerType.BLOCK_CACHE_MISS) return
                        when (calls.incrementAndFetch()) {
                            1 -> {
                                oldStarted.complete(Unit)
                                runBlocking { releaseOld.await() }
                            }
                            2 -> {
                                newStarted.complete(Unit)
                                runBlocking { releaseNew.await() }
                            }
                            else -> newContinues.complete(Unit)
                        }
                    }

                    override fun histogramCallback(histogramType: HistogramType, histogramData: HistogramData) = Unit
                }
                val collector = StatisticsCollector(listOf(StatsCollectorInput(statistics, callback)), 1)
                try {
                    collector.start()
                    withTimeout(5_000) { oldStarted.await() }
                    collector.shutDown(1)
                    collector.start()
                    withTimeout(5_000) { newStarted.await() }

                    releaseOld.complete(Unit)
                    delay(100)
                    releaseNew.complete(Unit)
                    withTimeout(5_000) { newContinues.await() }
                } finally {
                    releaseOld.complete(Unit)
                    releaseNew.complete(Unit)
                    collector.shutDown(5_000)
                }
            }
        }
    }

    @Test
    fun zeroShutdownTimeoutDoesNotWaitForActiveCallback() = runBlocking {
        Statistics().use { statistics ->
            Options().setStatistics(statistics).use {
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val stopped = CompletableDeferred<Unit>()
                val callback = object : StatisticsCollectorCallback {
                    override fun tickerCallback(tickerType: TickerType, tickerCount: Long) {
                        started.complete(Unit)
                        runBlocking { release.await() }
                        stopped.complete(Unit)
                    }

                    override fun histogramCallback(histogramType: HistogramType, histogramData: HistogramData) = Unit
                }
                val collector = StatisticsCollector(listOf(StatsCollectorInput(statistics, callback)), 1)
                try {
                    collector.start()
                    withTimeout(5_000) { started.await() }
                    val shutdown = async(Dispatchers.Default) { collector.shutDown(0) }
                    withTimeout(5_000) { shutdown.await() }
                } finally {
                    release.complete(Unit)
                    collector.shutDown(5_000)
                }
                withTimeout(5_000) { stopped.await() }
            }
        }
    }

    @Test
    fun settingStatisticsAgainOrRejectingClosedStatisticsPreservesTheCollector() {
        val closed = Statistics().also { it.close() }
        Statistics().use { statistics ->
            Options().setCreateIfMissing(true).setStatistics(statistics).use { options ->
                openRocksDB(options, createTestDBFolder("statistics-collector-reattach")).use { db ->
                    db.put(byteArrayOf(1), byteArrayOf(1))
                    options.setStatistics(statistics)
                    assertFailsWith<IllegalStateException> { options.setStatistics(closed) }
                    assertSame(statistics, options.statistics())
                    db.put(byteArrayOf(2), byteArrayOf(2))
                    assertEquals(2L, statistics.getTickerCount(TickerType.NUMBER_KEYS_WRITTEN))
                }
            }
            DBOptions().setStatistics(statistics).use { options ->
                assertFailsWith<IllegalStateException> { options.setStatistics(closed) }
                assertSame(statistics, options.statistics())
                assertTrue(statistics.isAttachedToNative())
            }
        }
    }

    @Test
    fun statisticsCollectorStartShutdownCanRepeatRapidly() {
        val dbPath = createTestDBFolder("StatisticsCollectorNativeTest")
        Statistics().use { statistics ->
            statistics.setStatsLevel(StatsLevel.ALL)

            Options().setCreateIfMissing(true).use { options ->
                options.setStatistics(statistics)

                openRocksDB(options, dbPath).use { db ->
                    val tickerCallbackCount = ThreadSafeCounter()
                    val histogramCallbackCount = ThreadSafeCounter()

                    val callback = object : StatisticsCollectorCallback {
                        override fun tickerCallback(tickerType: TickerType, tickerCount: Long) {
                            tickerCallbackCount.increment()
                        }

                        override fun histogramCallback(
                            histogramType: HistogramType,
                            histogramData: HistogramData
                        ) {
                            histogramCallbackCount.increment()
                        }
                    }

                    val collector = StatisticsCollector(
                        listOf(StatsCollectorInput(statistics, callback)),
                        0
                    )

                    repeat(50) { index ->
                        collector.start()
                        collector.start()

                        val key = "stats-race-key-$index".encodeToByteArray()
                        val value = ByteArray(16) { index.toByte() }
                        db.put(key, value)
                        db.get(key)

                        collector.shutDown(1_000)
                        collector.shutDown(0)
                    }

                    collector.start()
                    repeat(10) { index ->
                        val key = "stats-race-final-key-$index".encodeToByteArray()
                        val value = ByteArray(16) { (index + 1).toByte() }
                        db.put(key, value)
                        db.get(key)
                    }

                    val timeout = 5.seconds
                    val timer = TimeSource.Monotonic.markNow()
                    while ((tickerCallbackCount.value() == 0 || histogramCallbackCount.value() == 0) &&
                        timer.elapsedNow() < timeout
                    ) {
                        sleepMillis(50)
                    }

                    collector.shutDown(1_000)

                    assertTrue(tickerCallbackCount.value() > 0, "Ticker callbacks should survive repeated start/shutdown")
                    assertTrue(histogramCallbackCount.value() > 0, "Histogram callbacks should survive repeated start/shutdown")
                }
            }
        }
    }
}
