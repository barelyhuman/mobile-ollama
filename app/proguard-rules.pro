# Crash reports are shown to the user as stack traces, so keep class and method names readable.
-dontobfuscate

# Keep line numbers in stack traces.
-keepattributes SourceFile,LineNumberTable

# The JNI keep rules live in engine/consumer-rules.pro. kotlinx.serialization, OkHttp and Compose ship their own rules.
