package maryk.rocksdb

import rocksdb.rocksdb_statistics_level_all
import rocksdb.rocksdb_statistics_level_disable_all
import rocksdb.rocksdb_statistics_level_except_detailed_timers
import rocksdb.rocksdb_statistics_level_except_histogram_or_timers
import rocksdb.rocksdb_statistics_level_except_tickers
import rocksdb.rocksdb_statistics_level_except_time_for_mutex
import rocksdb.rocksdb_statistics_level_except_timers

actual enum class StatsLevel(
    internal val value: UByte
) {
    DISABLE_ALL(rocksdb_statistics_level_disable_all.toUByte()),
    EXCEPT_TICKERS(rocksdb_statistics_level_except_tickers.toUByte()),
    EXCEPT_HISTOGRAM_OR_TIMERS(rocksdb_statistics_level_except_histogram_or_timers.toUByte()),
    EXCEPT_TIMERS(rocksdb_statistics_level_except_timers.toUByte()),
    EXCEPT_DETAILED_TIMERS(rocksdb_statistics_level_except_detailed_timers.toUByte()),
    EXCEPT_TIME_FOR_MUTEX(rocksdb_statistics_level_except_time_for_mutex.toUByte()),
    ALL(rocksdb_statistics_level_all.toUByte());
}

fun getStatsLevel(value: UByte): StatsLevel {
    // Both disable-all names have the same C value. Return the canonical one.
    for (level in StatsLevel.entries) {
        if (level.value == value) {
            return level
        }
    }
    throw IllegalArgumentException("Illegal value provided for StatsLevel.")
}
