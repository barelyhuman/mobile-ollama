package com.barelyhuman.kamal.data

import android.content.Context
import org.robolectric.RuntimeEnvironment
import com.barelyhuman.kamal.assistant.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrefsSettingsStoreTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    @Before fun clear() { prefs.edit().clear().commit() }

    @Test fun `settings from the old app are replaced by the new defaults`() {
        prefs.edit().putString("app", """{"baseUrl":"http://x","numCtx":16384,"temperature":1.4,"defaultModel":"old","useGpu":false}""").commit()
        val loaded = PrefsSettingsStore(context).load()
        assertEquals(AppSettings(), loaded)
        // and written back, so the old values are gone for good
        val raw = prefs.getString("app", "")!!
        assertFalse(raw.contains("baseUrl"))
        assertEquals(AppSettings(), PrefsSettingsStore(context).load())
    }

    @Test fun `new settings round trip and are kept`() {
        val store = PrefsSettingsStore(context)
        val s = AppSettings(numCtx = 8_192, temperature = 0.3, defaultModel = "m.gguf", useGpu = false)
        store.save(s)
        assertEquals(s, store.load())
    }

    @Test fun `nothing stored gives the defaults and garbage does too`() {
        assertEquals(AppSettings(), PrefsSettingsStore(context).load())
        prefs.edit().putString("app", "not json").commit()
        assertEquals(AppSettings(), PrefsSettingsStore(context).load())
        assertTrue(AppSettings().numCtx < 16_384)
    }
}
