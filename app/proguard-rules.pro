# org.json and Android framework classes need no rules. GeckoView ships its own consumer rules.
-keepattributes SourceFile,LineNumberTable

# tor-android's native code looks up Java fields/methods by name (JNI); R8 must not rename or strip them.
# Without this, turning Tor on crashed release builds: NoSuchFieldError "torConfiguration" in TorService.
-keep class org.torproject.jni.** { *; }
-keep class net.freehaven.tor.control.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
