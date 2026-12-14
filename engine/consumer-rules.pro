# Everything the native engine (libkamal_engine.so) touches by name: JNI native methods, FindClass/ThrowNew, GetMethodID.
-keep class com.barelyhuman.kamal.engine.JniApi { *; }
-keepclasseswithmembernames class * { native <methods>; }
-keep class com.barelyhuman.kamal.engine.EngineException { <init>(java.lang.String); }
-keep interface com.barelyhuman.kamal.engine.BytesCallback { *; }
-keep class * implements com.barelyhuman.kamal.engine.BytesCallback { *; }
