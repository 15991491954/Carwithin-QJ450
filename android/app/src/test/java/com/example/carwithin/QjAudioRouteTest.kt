package com.example.carwithin

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QjAudioRouteTest {
    @Test fun usbDacAndAccessoryOutputsArePhysicalDevices() {
        for (usb in listOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY)) {
            assertEquals(1, qjPhysicalOutputIndex(listOf(speaker, usb)))
            assertNull(qjPhysicalOutputIndex(listOf(speaker, usb, bluetooth)))
        }
    }

    private val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    private val bluetooth = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP

    @Test fun speakerUsedWhenNoExternalOutputExists() {
        assertEquals(1, qjPhysicalOutputIndex(listOf(AudioDeviceInfo.TYPE_REMOTE_SUBMIX, speaker)))
        assertNull(qjPhysicalOutputIndex(emptyList()))
    }

    @Test fun onlyExternalDevicePreferred() {
        assertEquals(1, qjPhysicalOutputIndex(listOf(speaker, bluetooth)))
        assertEquals(0, qjPhysicalOutputIndex(listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, speaker)))
    }

    @Test fun multipleExternalDevicesRespectSystemSelection() {
        assertNull(qjPhysicalOutputIndex(listOf(speaker, bluetooth, AudioDeviceInfo.TYPE_USB_HEADSET)))
        assertNull(qjPhysicalOutputIndex(listOf(bluetooth, bluetooth, speaker)))
    }
}
