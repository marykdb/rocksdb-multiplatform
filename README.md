[![GitHub license](https://img.shields.io/badge/license-Apache%20License%202.0-blue.svg?style=flat)](https://www.apache.org/licenses/LICENSE-2.0)
[![Download](https://img.shields.io/maven-central/v/io.maryk.rocksdb/rocksdb-multiplatform)](https://central.sonatype.com/artifact/io.maryk.rocksdb/rocksdb-multiplatform)

# Kotlin Multiplatform bindings for RocksDB

Kotlin Multiplatform bindings for [RocksDB](https://rocksdb.org), an embedded key-value store for disk-based storage.
Use a shared Kotlin API across JVM, Android, and Kotlin/Native targets.

JVM and Android use the RocksDB Java API. Kotlin/Native uses prebuilt native binaries from
[build-rocksdb](https://github.com/marykdb/build-rocksdb).

## API support

The common Kotlin API covers database operations, transactions, column families, configuration,
and maintenance. JVM and Android applications can also use RocksJava APIs directly.

## Supported platforms

- **JVM** - linux32, linux32-musl, linux64, linux64-musl, macOS, win64 (Same as RocksDBJava)
- **Android** - arm64-v8a, armeabi-v7a, x86, x86_64 (Default Android native build targets)

### Kotlin/Native targets

- **macOS**: macosArm64 (Apple silicon)
- **iOS**: iosArm64 & iosSimulatorArm64
- **watchOS**: watchosArm64, watchosDeviceArm64 & watchosSimulatorArm64
- **tvOS**: tvosArm64 & tvosSimulatorArm64
- **Linux**: linuxX64 & linuxArm64
- **Windows**: mingwX64
- **Android**: androidNativeArm32, androidNativeArm64, androidNativeX86 & androidNativeX64 (deprecated by Kotlin)

Intel Mac applications can use the JVM artifact.

## Gradle Dependency

The dependency is published in Maven Central. Set `rocksdbVersion` to the version you want to use.

```kotlin
implementation("io.maryk.rocksdb:rocksdb-multiplatform:$rocksdbVersion")
```

### Android

The Android AAR requires compile SDK 36 or newer and core library desugaring.
Enable `isCoreLibraryDesugaringEnabled` in `android.compileOptions` and add a
`desugar_jdk_libs` dependency. The [Gradle build](build.gradle.kts) shows the version used by this project.

## Usage Example

Use `use` to close the database handle when the block exits.

```kotlin
openRocksDB("path_to_store_on_disk").use { db ->
    val key = "test".encodeToByteArray()
    db.put(key, "value".encodeToByteArray())

    val value = db.get(key)

    println(value?.decodeToString())
}
```

## Documentation

- [API source](src/commonMain/kotlin/maryk/rocksdb)
- [Configuration guide](docs/configuration.md) — filters, caches, merge operators, compression, and logging
- [Data operations and recovery](docs/data-operations.md) — write batches, backups, and compatibility
- [Tests and examples](src/commonTest/kotlin/maryk/rocksdb)

## Contributing

Use the checked-in Gradle wrapper and the JDK and Xcode versions in the [CI workflow](.github/workflows/build.yml).

Run a cross-linked Native test executable with `sh test/run-native-test.sh path/to/test.kexe`.
The runner creates a fresh working directory under `${TMPDIR:-/tmp}`. For Linux containers,
keep that temporary directory on container-local storage so the test databases use the Linux filesystem.

Run `./gradlew jvmStorageRecoveryTest` on macOS or Linux to verify a released database
and backup and test recovery after killing a JVM writer. For macOS Native, run
`./gradlew linkDebugTestMacosArm64` followed by
`java test/StorageRecoveryRunner.java native build/bin/macosArm64/debugTest/test.kexe` from the repository root.
The runner uses Java 21 and also accepts a Linux Native test executable.

We welcome contributions to the project! If you find a bug or want to suggest a new feature, please submit an issue or
submit a pull request.

## License

This project is licensed under the Apache License, Version 2.0. See the [LICENSE file](LICENSE) for details.
