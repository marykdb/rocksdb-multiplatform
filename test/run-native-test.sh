#!/bin/sh
set -eu

if [ "$#" -eq 0 ]; then
    printf 'Usage: %s <native-test-executable> [test arguments...]\n' "$0" >&2
    exit 2
fi

case "$1" in
    /*) executable=$1 ;;
    *) executable=$PWD/$1 ;;
esac
shift

work_dir=$(mktemp -d "${TMPDIR:-/tmp}/rocksdb-native-test.XXXXXXXX")
trap 'rm -rf -- "$work_dir"' EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

(
    cd "$work_dir"
    mkdir -p build/test-database
    exec "$executable" "$@"
)
