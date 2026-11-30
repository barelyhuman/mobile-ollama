package com.barelyhuman.mobileollama.data

import androidx.test.core.app.ApplicationProvider
import com.barelyhuman.mobileollama.ui.AppDeps
import com.barelyhuman.mobileollama.ui.RUNNER_ASSET
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The real app, not a fake: loads the runner the way the phone does. A fake runner file in every other test is
 * exactly how a wrong asset name once got through to a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RunnerAssetTest {
    @Test fun `the production app finds the runner program it uploads to new machines`() {
        val bytes = AppDeps.production(ApplicationProvider.getApplicationContext()).runnerDist()
        assertTrue("only ${bytes.size} bytes", bytes.size > 1_000_000)
        // a gzip file, exactly what the setup script unpacks (an uncompressed or renamed one means packaging changed it)
        assertEquals(0x1f.toByte(), bytes[0])
        assertEquals(0x8b.toByte(), bytes[1])
    }

    @Test fun `the asset name has no gz suffix, which Android's packaging would strip`() {
        assertTrue(RUNNER_ASSET, !RUNNER_ASSET.endsWith(".gz") && !RUNNER_ASSET.endsWith(".tgz"))
    }
}
