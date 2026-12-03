#!/bin/sh
set -eu

if [ "$#" -lt 1 ]; then
    printf 'Usage: %s <native-test-task> [Gradle options...]\n' "$0" >&2
    exit 2
fi

native_task=$1
shift
cd "$(dirname "$0")/.."
ROCKSDB_COMPARATOR_FIXTURE_ROOT=$(mktemp -d "${TMPDIR:-/tmp}/rocksdb-comparator.XXXXXXXX")
export ROCKSDB_COMPARATOR_FIXTURE_ROOT
trap 'rm -rf -- "$ROCKSDB_COMPARATOR_FIXTURE_ROOT"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

jvm_test=maryk.rocksdb.BuiltinComparatorJvmTest.crossPlatformFixtures
native_test=maryk.rocksdb.BuiltinComparatorNativeTest.crossPlatformFixtures
ROCKSDB_COMPARATOR_FIXTURE_PHASE=write ./gradlew "$@" jvmTest --rerun --tests "$jvm_test"
test -s "$ROCKSDB_COMPARATOR_FIXTURE_ROOT/jvm/CURRENT"
test -s "$ROCKSDB_COMPARATOR_FIXTURE_ROOT/jvm-custom/CURRENT"
./gradlew "$@" "$native_task" --rerun --tests "$native_test"
test -s "$ROCKSDB_COMPARATOR_FIXTURE_ROOT/native/CURRENT"
test -s "$ROCKSDB_COMPARATOR_FIXTURE_ROOT/native-legacy/CURRENT"
ROCKSDB_COMPARATOR_FIXTURE_PHASE=read ./gradlew "$@" jvmTest --rerun --tests "$jvm_test"
