package com.example.carwithin

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import org.junit.Rule
import org.junit.Test

class InstrumentStartupUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun waitingFrameShowsSpinnerAndCompletionHidesIt() {
        val progress = mutableStateOf<InstrumentStartupProgress?>(InstrumentStartupProgress(1, 0, "等待首帧"))
        compose.setContent { InstrumentStartupIndicator(progress.value) }
        compose.onNodeWithContentDescription("正在连接仪表").assertIsDisplayed()
        compose.onNodeWithText("等待首帧").assertIsDisplayed()
        compose.runOnIdle { progress.value = null }
        compose.onNodeWithContentDescription("正在连接仪表").assertDoesNotExist()
    }
}
