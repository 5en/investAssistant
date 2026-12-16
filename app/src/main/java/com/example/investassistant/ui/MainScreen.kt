package com.example.investassistant.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.investassistant.ui.compose.memo.MemoScreen
import com.example.investassistant.ui.compose.memo.SettingsScreen
import com.example.investassistant.ui.macro.MacroHistoryScreen
import com.example.investassistant.ui.macro.MacroScreen
import com.example.investassistant.ui.memo.MemoViewModel
import com.example.investassistant.ui.theme.BrandGreen

private data class MainTab(val label: String, val icon: ImageVector)

private val mainTabs = listOf(
    MainTab("备忘", Icons.Filled.Edit),
    MainTab("投资", Icons.AutoMirrored.Filled.List),
    MainTab("宏观", Icons.Filled.DateRange),
    MainTab("设置", Icons.Filled.Settings),
)

/**
 * 应用根界面：底部四个功能 Tab
 * 0 = 备忘（默认），1 = 投资（历史统计 · 系统可靠性），2 = 宏观周期，3 = 设置
 * 原「投资」记录功能已移至设置页入口（InvestmentActivity 次级页）。
 *
 * @param openReviewRequest 通知点击等外部入口请求打开复习流程
 * @param openMemoRequest 通知点击等外部入口请求切到备忘页（每月情境检查）
 */
@Composable
fun MainScreen(
    openReviewRequest: Boolean = false,
    onReviewRequestHandled: () -> Unit = {},
    openMemoRequest: Boolean = false,
    onMemoRequestHandled: () -> Unit = {}
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val memoViewModel: MemoViewModel = viewModel()
    var requestReview by remember { mutableStateOf(false) }

    LaunchedEffect(openReviewRequest) {
        if (openReviewRequest) {
            selectedTab = 0
            requestReview = true
            onReviewRequestHandled()
        }
    }

    LaunchedEffect(openMemoRequest) {
        if (openMemoRequest) {
            selectedTab = 0
            onMemoRequestHandled()
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                mainTabs.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = BrandGreen,
                            selectedTextColor = BrandGreen,
                            indicatorColor = BrandGreen.copy(alpha = 0.12f),
                            unselectedIconColor = Color.Gray,
                            unselectedTextColor = Color.Gray
                        )
                    )
                }
            }
        },
        // 顶部状态栏由各页面自行处理，外层 Scaffold 只负责底部导航栏
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> MemoScreen(
                    viewModel = memoViewModel,
                    openReview = requestReview,
                    onOpenReviewConsumed = { requestReview = false }
                )
                1 -> MacroHistoryScreen()
                2 -> MacroScreen()
                3 -> SettingsScreen(viewModel = memoViewModel)
            }
        }
    }
}
