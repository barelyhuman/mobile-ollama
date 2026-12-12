package com.barelyhuman.kamal

import android.app.Application
import android.os.Build
import com.barelyhuman.kamal.data.CrashReporter
import com.barelyhuman.kamal.engine.JniApi
import java.io.File

class KamalApp : Application() {
    override fun onCreate() {
        super.onCreate()
        crashReporter(this).install()
        // The model engine loads its per-CPU libraries from here.
        JniApi.init(applicationInfo.nativeLibraryDir)
    }

    companion object {
        fun crashReporter(app: Application) = CrashReporter(
            file = File(app.filesDir, "last-crash.txt"),
            info = ::deviceInfo,
        )

        fun deviceInfo() = "App ${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}"
    }
}
