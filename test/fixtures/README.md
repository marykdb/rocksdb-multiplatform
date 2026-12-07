# RocksDB 11.8.1.3 upgrade fixture

`upgrade-11.8.1.3.zip` contains a database and backup ID 1 created by the published JVM binding. Both contain the default family and a binary-named family (`ff 00 61`) using the legacy reverse bytewise comparator and comma-delimited string append operator. The flushed SSTs contain the base values, and the WAL contains the pending merge operand. The backup predates `BackupManifest`.

To regenerate the fixture, run `GenerateUpgradeFixture.java` with JDK 21 and these Maven Central artifacts on the classpath, in an empty temporary directory supplied as the program's argument.

| Artifact | SHA-256 |
| --- | --- |
| `io.maryk.rocksdb:rocksdb-multiplatform-jvm:11.8.1.3` | `e9990ae624d6a42702ffdb6b5dae6f243ca09a7a0eacbe4979fb7def3f5ce142` |
| `org.rocksdb:rocksdbjni:11.8.1` | `628ed387887f4a431df480857954df2a28b4389bfe24858ccdec611cabf65dbf` |
| `org.jetbrains.kotlin:kotlin-stdlib:2.4.21` | `bd8250210584cb659847dce9cda660f8e9906e5def7fbebcea93dc6dcb6a88a3` |

```sh
fixture_root=$(mktemp -d)
java --class-path "$release_jar:$jni_jar:$stdlib_jar" test/fixtures/GenerateUpgradeFixture.java "$fixture_root"
(cd "$fixture_root" && zip -q -r upgrade-11.8.1.3.zip db backup -x '*/LOG' '*/LOCK')
```

The new archive is in the temporary directory. Keep the numbered `.log` files, which contain the WAL records needed to reconstruct the merged value. RocksDB generates new database identities and backup timestamps on each run.
