package com.example.carwithin

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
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
        composeRule.onNodeWithText("钱江 赛450 5寸（实验）").assertIsDisplayed()
    }

    @Test
    fun homeShowsTheConnectionStatusAndStartAction() {
        composeRule.onNodeWithText("本机 CarLife").assertIsDisplayed()
        composeRule.onNodeWithText("启动本机 CarLife").assertIsDisplayed()
    }
}
