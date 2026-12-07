// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.main

import android.content.Context
import android.content.pm.ActivityInfo
import android.provider.Settings
import android.view.Surface

object OrientationPolicy {
    fun resolveMainActivityOrientation(
        accelerometerRotation: Int,
        userRotation: Int,
        isTablet: Boolean = false
    ): Int {
        if (accelerometerRotation != 0) {
            return ActivityInfo.SCREEN_ORIENTATION_USER
        }
        if (!isTablet) {
            return ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
        }
        return if (userRotation == Surface.ROTATION_0 || userRotation == Surface.ROTATION_180) {
            ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_USER
        }
    }

    fun resolveMainActivityOrientation(context: Context): Int {
        val accel = runCatching {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.ACCELEROMETER_ROTATION,
                0
            )
        }.getOrDefault(0)
        val userRot = runCatching {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.USER_ROTATION,
                Surface.ROTATION_0
            )
        }.getOrDefault(Surface.ROTATION_0)
        val isTablet = context.resources.configuration.smallestScreenWidthDp >= 600
        return resolveMainActivityOrientation(accel, userRot, isTablet = isTablet)
    }
}
