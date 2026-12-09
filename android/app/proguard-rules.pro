# Slice 0 是 debug-only 的真机验证包，release 也不开 minify。
# 保留 Tink 的反射入口是官方建议（避免将来开 minify 时 keyset 反射失效）。
-keep class com.google.crypto.tink.** { *; }
-keep class com.google.protobuf.** { *; }
