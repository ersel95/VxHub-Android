package com.vxhub.internal.device

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.vxhub.VxHubConfig
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29]) // up to Android 10 the system answers without <queries>
class InstalledAppsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun whatsappIsInstalled() {
        shadowOf(app.packageManager).installPackage(
            PackageInfo().apply {
                packageName = "com.whatsapp"
                applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp"; enabled = true }
            },
        )
    }

    @Test
    fun onByDefault() {
        assertThat(VxHubConfig("9b2e4c1a-3f5d-4e6a-8b7c-1d2e3f4a5b6c").collectInstalledApps).isTrue()
        val found = DeviceConfig.collect(app).installedApps
        assertThat(found.keys).containsExactly("fb", "instagram", "snapchat", "tiktok", "whatsapp")
        assertThat(found["whatsapp"]).isTrue()
        assertThat(found["fb"]).isFalse()
    }

    @Test
    fun offSendsAnEmptyList() {
        assertThat(DeviceConfig.collect(app, installedApps = false).installedApps).isEmpty()
    }
}
