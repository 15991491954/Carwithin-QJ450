package com.example.carwithin

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.runtime.State
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InterfaceLayoutTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun outputPickerSearchShowsMatchingModelWithoutHistorySection() {
        composeRule.onNodeWithText("当前输出").performClick()
        composeRule.onNodeWithText("选择输出设备").assertIsDisplayed()
        composeRule.onNodeWithText("搜索品牌或车型").performTextInput("赛450")
        composeRule.onNode(hasText("钱江 赛450 5寸（实验）") and hasAnyAncestor(isDialog())).assertIsDisplayed()
    }

    @Test
    fun homeShowsTheConnectionStatusAndStartAction() {
        composeRule.onNodeWithText("本机 CarLife").assertIsDisplayed()
        composeRule.onNodeWithText("启动本机 CarLife").assertIsDisplayed()
    }

    @Test
    fun connectingSpinnerStaysInsideHomeActionWithoutMovingTheButton() {
        composeRule.onNodeWithText("启动本机 CarLife").assertIsDisplayed()
        lateinit var state: MutableStateFlow<ProjectionState>
        lateinit var original: ProjectionState
        composeRule.runOnIdle {
            @Suppress("UNCHECKED_CAST")
            val serviceState = MainActivity::class.java.getDeclaredField("projection\$delegate")
                .apply { isAccessible = true }.get(composeRule.activity) as State<ProjectionService?>
            val service = serviceState.value
            assertNotNull("home service was not bound", service)
            @Suppress("UNCHECKED_CAST")
            state = ProjectionService::class.java.getDeclaredField("mutableState")
                .apply { isAccessible = true }.get(service) as MutableStateFlow<ProjectionState>
            original = state.value
            state.value = original.copy(carLifeRunning = false, model = InstrumentModel.QJ_SAISAI450_5,
                instrumentStartup = null)
        }
        try {
            val originalBounds = composeRule.onNodeWithTag("home-carlife-action").fetchSemanticsNode().boundsInRoot
            composeRule.runOnIdle {
                state.value = state.value.copy(instrumentStartup = InstrumentStartupProgress(1, 0, "等待首帧"))
            }
            val connecting = composeRule.onNodeWithText("正在连接 · 点击停止")
            connecting.assertIsDisplayed().assert(hasClickAction())
            composeRule.onNodeWithTag("home-instrument-startup-spinner", useUnmergedTree = true)
                .assertIsDisplayed()
            composeRule.onNodeWithTag("home-carlife-action").assert(hasClickAction())
            assertEquals(originalBounds, composeRule.onNodeWithTag("home-carlife-action").fetchSemanticsNode().boundsInRoot)
            composeRule.runOnIdle { state.value = state.value.copy(instrumentStartup = null) }
            composeRule.onNodeWithTag("home-instrument-startup-spinner", useUnmergedTree = true).assertDoesNotExist()
            assertEquals(originalBounds, composeRule.onNodeWithTag("home-carlife-action").fetchSemanticsNode().boundsInRoot)
        } finally {
            composeRule.runOnIdle { state.value = original }
        }
    }
}
