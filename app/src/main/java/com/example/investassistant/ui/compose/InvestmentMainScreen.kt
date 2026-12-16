package com.example.investassistant.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.investassistant.ui.theme.InvestColors
import com.example.investassistant.ui.viewmodel.InvestmentViewModel

@Preview
@Composable
fun InvestmentMainScreen(navigationCallback: () -> Unit, showBackButton: Boolean = false) {
    val viewModel: InvestmentViewModel = viewModel()
    val selectedTabIndex = viewModel.selectedTabIndex.collectAsState().value

    Scaffold(
        topBar = {
            InvestmentTopBar({ navigationCallback() }, showBackIcon = showBackButton) // 顶部导航栏
        },
        // 状态栏由内层 TopBar 处理；独立 Activity 无外层 Scaffold，底部系统导航栏 inset 由本层处理
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Bottom)
    ) { innerPadding ->
        // 核心修改：用Column垂直布局包裹Tab栏和页面内容
        // Column占满全屏，先显示Tab栏，再显示页面内容
        Column(
            modifier = Modifier
                .fillMaxSize() // 占满整个屏幕
                .padding(innerPadding) // 应用Scaffold的内边距（避免被TopBar遮挡）
                .background(InvestColors.PageBg) // 柔和浅灰页面背景
        ) {
            val tabs = listOf("记录投资", "历史记录", "统计分析")

            // 分段胶囊式 Tab 栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                tabs.forEachIndexed { index, title ->
                    val selected = selectedTabIndex == index
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (selected) InvestColors.Accent else Color.Transparent)
                            .clickable { viewModel.switchTab(index) }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = title,
                            fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) Color.White else InvestColors.TextSecondary
                        )
                    }
                }
            }

            // 页面内容：占Column剩余的所有空间（关键：weight(1f)）
            // 关键修改2：用weight(1f)让内容区占满Tab栏下方的剩余空间
            Column(
                modifier = Modifier
                    .weight(1f) // 占剩余空间
                    .fillMaxWidth() // 占满宽度
            ) {
                // 根据选中的Tab显示对应页面
                when (selectedTabIndex) {
                    0 -> RecordInvestmentScreen(
                        viewModel = viewModel,
                        onSavePendingRecord = { record ->
                            // 处理新建记录的保存（如添加到viewModel的pendingRecords）
                            viewModel.addPendingRecord(record)
                        },
                        onRecordResult = { record, profit, note ->
                            // 处理记录结果的业务（如更新记录收益、从pendingRecords移除）
                            viewModel.recordResult(record.id, profit, note)
                        }
                    )

                    1 -> HistoryScreen(
                        records = viewModel.records,
                        onClearAllClick = {
                            viewModel.clearRecordResult()
                        },
                        onDeleteRecord = { record -> viewModel.deleteRecord(record) },
                        modifier = Modifier.fillMaxSize()
                    )

                    2 -> StatisticsScreen(
                        viewModel = viewModel,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}