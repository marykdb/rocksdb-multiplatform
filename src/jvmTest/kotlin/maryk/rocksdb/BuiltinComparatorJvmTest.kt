package maryk.rocksdb

import maryk.rocksdb.util.BytewiseComparator
import maryk.rocksdb.util.ReverseBytewiseComparator
import maryk.rocksdb.util.createTestDBFolder
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BuiltinComparatorJvmTest {
    init { loadRocksDBLibrary() }

    @Test
    fun crossPlatformFixtures() {
        val root = System.getenv("ROCKSDB_COMPARATOR_FIXTURE_ROOT") ?: return
        when (val phase = System.getenv("ROCKSDB_COMPARATOR_FIXTURE_PHASE")) {
            "write" -> {
                createComparatorFixture("$root/jvm", legacy = false)
                createComparatorFixture("$root/jvm-custom", legacy = true)
            }
            "read" -> {
                verifyComparatorFixture("$root/native", legacy = false)
                verifyComparatorFixture("$root/native-legacy", legacy = true)
                verifyReattachedCallbacks("$root/native-legacy")
            }
            else -> error("Expected a JVM comparator fixture phase, got '$phase'.")
        }
    }

    @Test
    fun rocksJavaLoadedOptionsRequireExplicitLegacyCallbacks() {
        val path = createTestDBFolder("rocksjava-legacy-comparator")
        createComparatorFixture(path, legacy = true)
        val failure = assertFailsWith<RocksDBException> { verifyLoadedLegacyComparatorFixture(path) }
        assertTrue(failure.message.orEmpty().contains("rocksdb.java.BytewiseComparator"), failure.message)
        verifyReattachedCallbacks(path)
    }

    private fun verifyReattachedCallbacks(path: String) {
        BytewiseComparator(null).use { forward ->
            ReverseBytewiseComparator(null).use { reverse ->
                verifyLoadedLegacyComparatorFixture(path) { descriptors ->
                    descriptors.single { it.getName().contentEquals("forward".encodeToByteArray()) }
                        .getOptions().setComparator(forward)
                    descriptors.single { it.getName().contentEquals("reverse".encodeToByteArray()) }
                        .getOptions().setComparator(reverse)
                }
            }
        }
    }
}
