// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.main

import android.content.pm.ActivityInfo
import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Test

class OrientationPolicyTest {

    @Test
    fun lockedPortrait0_returnsUserPortrait() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT,
            OrientationPolicy.resolveMainActivityOrientation(
                accelerometerRotation = 0,
                userRotation = Surface.ROTATION_0
            )
        )
    }

    @Test
    fun lockedPortrait180_returnsUserPortrait() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT,
            OrientationPolicy.resolveMainActivityOrientation(
                accelerometerRotation = 0,
                userRotation = Surface.ROTATION_180
            )
        )
    }

    @Test
    fun phoneLocked_returnsUserPortraitEvenWithPollutedUserRotation() {
        listOf(
            Surface.ROTATION_0,
            Surface.ROTATION_90,
            Surface.ROTATION_180,
            Surface.ROTATION_270
        ).forEach { rot ->
            assertEquals(
                ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT,
                OrientationPolicy.resolveMainActivityOrientation(
                    accelerometerRotation = 0,
                    userRotation = rot,
                    isTablet = false
                )
            )
        }
    }

    @Test
    fun tabletLockedLandscape90_returnsUser() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_USER,
            OrientationPolicy.resolveMainActivityOrientation(
                accelerometerRotation = 0,
                userRotation = Surface.ROTATION_90,
                isTablet = true
            )
        )
    }

    @Test
    fun tabletLockedLandscape270_returnsUser() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_USER,
            OrientationPolicy.resolveMainActivityOrientation(
                accelerometerRotation = 0,
                userRotation = Surface.ROTATION_270,
                isTablet = true
            )
        )
    }

    @Test
    fun autoRotateEnabled_returnsUserForPhoneAndTablet() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_USER,
            OrientationPolicy.resolveMainActivityOrientation(
                accelerometerRotation = 1,
                userRotation = Surface.ROTATION_0,
                isTablet = false
            )
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_USER,
            OrientationPolicy.resolveMainActivityOrientation(
                accelerometerRotation = 1,
                userRotation = Surface.ROTATION_0,
                isTablet = true
            )
        )
    }
}
