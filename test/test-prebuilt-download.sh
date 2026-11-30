#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
ROCKSDB_PREBUILT_TEST="$(mktemp -d)"
export ROCKSDB_PREBUILT_TEST
trap 'rm -rf "$ROCKSDB_PREBUILT_TEST"' EXIT

cat > "$ROCKSDB_PREBUILT_TEST/init.gradle" <<'GRADLE'
gradle.beforeProject { project ->
    if (project == project.rootProject) {
        project.layout.buildDirectory.set(project.file(System.getenv('ROCKSDB_PREBUILT_TEST') + '/build'))
    }
}
GRADLE

source_bundle="$ROCKSDB_PREBUILT_TEST/input"
output_bundle="$ROCKSDB_PREBUILT_TEST/build/rocksdb/macosArm64"
cached_archive="$ROCKSDB_PREBUILT_TEST/build/rocksdb-downloads/rocksdb-macos-arm64.zip"
mkdir -p "$source_bundle/include/rocksdb" "$source_bundle/lib" "$(dirname "$cached_archive")"
read -r -a libraries <<< "$(sed -n 's/^staticLibraries = //p' src/nativeInterop/cinterop/rocksdb.def)"
printf 'header\n' > "$source_bundle/include/rocksdb/c.h"
for archive in "${libraries[@]}"; do
    printf 'fixture\n' > "$source_bundle/lib/$archive"
done

pack_and_hash() {
    rm -f "$cached_archive"
    (cd "$source_bundle" && zip -q -r "$cached_archive" include lib)
    shasum -a 256 "$cached_archive" | awk '{print $1}'
}

download() {
    ./gradlew --offline -I "$ROCKSDB_PREBUILT_TEST/init.gradle" \
        "-ProcksdbPrebuiltSha.macosArm64=$1" downloadRocksdbMacosArm64
}

checksum="$(pack_and_hash)"
download "$checksum"
rm "$output_bundle/lib/libsnappy.a"
download "$checksum"
test -s "$output_bundle/lib/libsnappy.a"

: > "$output_bundle/lib/libsnappy.a"
download "$checksum"
test -s "$output_bundle/lib/libsnappy.a"

printf 'damaged\n' > "$output_bundle/lib/libsnappy.a"
download "$checksum"
cmp "$source_bundle/lib/libsnappy.a" "$output_bundle/lib/libsnappy.a"

rm "$source_bundle/lib/libsnappy.a"
checksum="$(pack_and_hash)"
if download "$checksum" > "$ROCKSDB_PREBUILT_TEST/incomplete.log" 2>&1; then
    echo 'Incomplete archive was accepted.' >&2
    exit 1
fi
rg 'Missing or empty: lib/libsnappy.a' "$ROCKSDB_PREBUILT_TEST/incomplete.log"
test -s "$output_bundle/lib/libsnappy.a"
echo 'Native prebuilt download tests passed.'
