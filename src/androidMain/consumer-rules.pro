# RocksJava JNI resolves constructors and callbacks by name. The shared wrappers
# also read RocksJava's private handle and option methods.
-keep,allowoptimization class org.rocksdb.** { *; }
