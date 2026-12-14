package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QianjiangWideCanvasTest {
    /** 2026-12-13：OPPO Car+ 未接受 800×352 / 1920×960，用户要求可试验其他宽屏尺寸。 */
    @Test
    fun qianjiangRequestsTheSelectedWideCanvas() {
        QjWideCanvas.entries.filter { it != QjWideCanvas.CURRENT }.forEach {
            assertEquals(it.name, it.width to it.height, qianjiangWideCanvasRequest(it, InstrumentModel.QJ_SAISAI450_5))
        }
    }

    /** 还原项：选“当前尺寸”时不覆盖原有申请逻辑（含“高德完整地图”分支）。 */
    @Test
    fun currentChoiceKeepsTheExistingRequest() {
        assertNull(qianjiangWideCanvasRequest(QjWideCanvas.CURRENT, InstrumentModel.QJ_SAISAI450_5))
    }

    @Test
    fun otherModelsAreNeverAffected() {
        InstrumentModel.entries.filter { it != InstrumentModel.QJ_SAISAI450_5 }.forEach { model ->
            QjWideCanvas.entries.forEach { choice ->
                assertNull("${model.name}/${choice.name}", qianjiangWideCanvasRequest(choice, model))
            }
        }
    }

    @Test
    fun candidatesMatchTheInstrumentRatioAndAreMacroblockAligned() {
        QjWideCanvas.entries.filter { it != QjWideCanvas.CURRENT }.forEach {
            assertEquals(it.name, 0, it.width % 16)
            assertEquals(it.name, 0, it.height % 16)
            val ratio = it.width.toDouble() / it.height
            assertTrue("${it.name} ratio $ratio", ratio in 2.2..2.33)
        }
    }

    @Test
    fun unknownSavedValueFallsBackToCurrent() {
        assertEquals(QjWideCanvas.CURRENT, QjWideCanvas.decode(null))
        assertEquals(QjWideCanvas.CURRENT, QjWideCanvas.decode("NOPE"))
        assertEquals(QjWideCanvas.W1600_704, QjWideCanvas.decode("W1600_704"))
    }
}
