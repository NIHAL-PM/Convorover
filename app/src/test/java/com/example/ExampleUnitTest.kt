package com.example

import com.campus.roversensor.CameraLens
import com.campus.roversensor.ImuMath
import com.campus.roversensor.MountOrientation
import com.campus.roversensor.ValidationUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun ipv4AndHostnameValidationWorks() {
        assertNull(ValidationUtil.validateHostOrIp("100.64.0.1"))
        assertNull(ValidationUtil.validateHostOrIp("rover-pc.local"))
        assertNotNull(ValidationUtil.validateHostOrIp(""))
        assertNotNull(ValidationUtil.validateHostOrIp("   "))
        assertNotNull(ValidationUtil.validateHostOrIp("999.10.0.1"))
        assertNotNull(ValidationUtil.validateHostOrIp("100.64. 0.1"))
    }

    @Test
    fun udpPortValidationWorks() {
        assertNull(ValidationUtil.validatePort("5005"))
        assertNull(ValidationUtil.validatePort("1"))
        assertNull(ValidationUtil.validatePort("65535"))
        assertNotNull(ValidationUtil.validatePort(""))
        assertNotNull(ValidationUtil.validatePort("0"))
        assertNotNull(ValidationUtil.validatePort("70000"))
    }

    @Test
    fun mountRotationTagsMatchAllOrientations() {
        assertEquals(90, MountOrientation.PORTRAIT_UPRIGHT.rotationDegrees(CameraLens.BACK, 90))
        assertEquals(270, MountOrientation.PORTRAIT_INVERTED.rotationDegrees(CameraLens.BACK, 90))
        assertEquals(0, MountOrientation.LANDSCAPE_LEFT.rotationDegrees(CameraLens.BACK, 90))
        assertEquals(180, MountOrientation.LANDSCAPE_RIGHT.rotationDegrees(CameraLens.BACK, 90))
        assertEquals(90, MountOrientation.FLAT_HORIZONTAL.rotationDegrees(CameraLens.BACK, 90))
        assertEquals(270, MountOrientation.FLAT_REVERSED.rotationDegrees(CameraLens.BACK, 90))
        assertEquals(90, MountOrientation.SCREEN_FWD_PORTRAIT.rotationDegrees(CameraLens.BACK, 90))
        assertEquals(0, MountOrientation.SCREEN_FWD_LANDSCAPE.rotationDegrees(CameraLens.BACK, 90))

        assertEquals(270, MountOrientation.PORTRAIT_UPRIGHT.rotationDegrees(CameraLens.FRONT, 270))
        assertEquals(90, MountOrientation.PORTRAIT_INVERTED.rotationDegrees(CameraLens.FRONT, 270))
        assertEquals(0, MountOrientation.LANDSCAPE_LEFT.rotationDegrees(CameraLens.FRONT, 270))
        assertEquals(180, MountOrientation.LANDSCAPE_RIGHT.rotationDegrees(CameraLens.FRONT, 270))
    }

    @Test
    fun roundingPreservesOneDecimalPlace() {
        assertEquals(-18.2f, ImuMath.round1(-18.24f), 0.001f)
        assertEquals(6.0f, ImuMath.round1(6.04f), 0.001f)
    }
}
