package com.example.investassistant.ui.activity

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.example.investassistant.ui.macro.MacroHistoryScreen

/**
 * 历史统计页（独立 Activity）：严格回测 + 实盘跟踪，仅沪深300。
 * 从宏观周期页底部入口进入。
 */
class MacroHistoryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MacroHistoryScreen(onBack = { finish() })
                }
            }
        }
    }
}
