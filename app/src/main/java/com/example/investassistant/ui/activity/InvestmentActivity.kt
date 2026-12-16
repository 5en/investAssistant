package com.example.investassistant.ui.activity

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.example.investassistant.ui.compose.InvestmentMainScreen

/**
 * 投资记录次级页面（记录投资 / 历史记录 / 统计分析），从设置页入口进入。
 */
class InvestmentActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    InvestmentMainScreen(navigationCallback = { finish() }, showBackButton = true)
                }
            }
        }
    }
}
