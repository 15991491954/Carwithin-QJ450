package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 钱江 24 款赛 450（qj5inch-cafc）档位的静态约束。 */
class QianjiangProfileTest {
    @Test
    fun qianjiangCaptureReplyOmitsZeroExtensionByteLikeEasyConnSdk() {
        val config = java.nio.ByteBuffer.allocate(32).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(800).putShort(352).putInt(0).putInt(2).putInt(2)
            .putShort(0).putShort(0).putInt(4_194_304).put(byteArrayOf(0, 0, 1, 0, 0, 0, 0, 0)).array()

        val reply = TailingConnection.easyConnQianjiangCaptureReply(config)

        assertEquals(8, reply.size)
        val fields = java.nio.ByteBuffer.wrap(reply).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, fields.int)
        assertEquals(800, fields.short.toInt())
        assertEquals(352, fields.short.toInt())
    }

    @Test
    fun qianjiangCaptureReplyIncludesNonzeroExtensionByte() {
        val config = java.nio.ByteBuffer.allocate(32).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(800).putShort(352).putInt(0).putInt(2).putInt(2)
            .putShort(0).putShort(0).putInt(4_194_304).put(byteArrayOf(0, 0, 1, 0, 0, 7, 0, 0)).array()

        val reply = TailingConnection.easyConnQianjiangCaptureReply(config)

        assertEquals(9, reply.size)
        assertEquals(7, reply[8].toInt())
    }

    @Test
    fun qianjiangCaptureReplyAlignsWidthAndHeightDownTo16() {
        // 官方 SDK 的 RlyConfigCapture 用 width & -16 / height & -16。
        val config = java.nio.ByteBuffer.allocate(32).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(810).putShort(350).putInt(0).putInt(2).putInt(2)
            .putShort(0).putShort(0).putInt(4_194_304).put(byteArrayOf(0, 0, 1, 0, 0, 0, 0, 0)).array()

        val reply = TailingConnection.easyConnQianjiangCaptureReply(config)

        val fields = java.nio.ByteBuffer.wrap(reply).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, fields.int)
        assertEquals(800, fields.short.toInt())
        assertEquals(336, fields.short.toInt())
    }

    @Test
    fun qianjiangProfileUsesEasyConnWithWaitForCallback() {
        val profile = StreamProfile.easyConnQianjiang(800, 400, 30, 3500000)
        assertEquals(StreamProfile.Transport.EASYCONN_QJ_TCP, profile.transport())
        assertTrue(profile.easyConn())
        assertTrue(profile.qianjiang())
        assertFalse(profile.hondaWake())
        assertFalse(profile.hondaTft())
    }

    @Test
    fun qianjiangAnnouncesOriginalAppPackage() {
        assertEquals("com.qianjiang.ranyoumotorcycle", StreamProfile.easyConnQianjiang(800, 400, 30, 3500000).pxcPackage("com.example.carwithin"))
        assertEquals("com.example.carwithin", StreamProfile.easyConn(1280, 720, 30, 3500000).pxcPackage("com.example.carwithin"))
    }

    @Test
    fun qianjiangTransportSurvivesPersistence() {
        val profile = StreamProfile.easyConnQianjiang(800, 400, 30, 3500000)
        val restored = StreamProfile.decode(profile.encode())
        assertEquals(StreamProfile.Transport.EASYCONN_QJ_TCP, restored.transport())
        assertEquals(800, restored.width())
        assertEquals(400, restored.height())
    }

    @Test
    fun deviceCatalogRecognizesQianjiangFamilyOnly() {
        assertTrue(DeviceCatalog.qianjiangCandidate("qj5inch-cafc"))
        assertTrue(DeviceCatalog.qianjiangCandidate("QJ7inch-1234"))
        assertFalse(DeviceCatalog.qianjiangCandidate("DIRECT-qj5inch-cafc"))
        assertFalse(DeviceCatalog.qianjiangCandidate("ZEEHO-AABBCC"))
        assertFalse(DeviceCatalog.qianjiangCandidate("TL-DASH-AABBCC"))
        assertFalse(DeviceCatalog.qianjiangCandidate("qj5incha"))
        assertFalse(DeviceCatalog.qianjiangCandidate(null))
    }

    @Test
    fun bikeModelMatchesOnlyQianjiangPeer() {
        val model = InstrumentModel.QJ_SAISAI450_5
        assertTrue(model.matchesP2p("qj5inch-cafc", false))
        assertFalse(model.matchesP2p("ZEEHO-AABBCC", false))
        assertFalse(model.matchesP2p("TL-DASH-AABBCC", false))
        assertFalse(model.matchesP2p("", false))
        assertTrue(model.matchesP2p("AnyPeer", true))
        assertFalse(model.supportsAp)
    }
}
