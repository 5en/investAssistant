package com.example.investassistant.ui.activity

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.example.investassistant.ui.MainScreen
import com.example.investassistant.ui.memo.notif.ReviewNotifier
import com.example.investassistant.ui.theme.InvestAssistantTheme

class MainActivity : ComponentActivity() {

    /** 通知点击等外部入口的"打开复习"请求 */
    private val openReviewRequest = mutableStateOf(false)

    /** 通知点击等外部入口的"打开备忘页"请求（每月情境检查通知） */
    private val openMemoRequest = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openReviewRequest.value =
            intent?.getBooleanExtra(ReviewNotifier.EXTRA_OPEN_REVIEW, false) == true
        openMemoRequest.value =
            intent?.getBooleanExtra(ReviewNotifier.EXTRA_OPEN_MEMO, false) == true
        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MainScreen(
                        openReviewRequest = openReviewRequest.value,
                        onReviewRequestHandled = { openReviewRequest.value = false },
                        openMemoRequest = openMemoRequest.value,
                        onMemoRequestHandled = { openMemoRequest.value = false }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(ReviewNotifier.EXTRA_OPEN_REVIEW, false)) {
            openReviewRequest.value = true
        }
        if (intent.getBooleanExtra(ReviewNotifier.EXTRA_OPEN_MEMO, false)) {
            openMemoRequest.value = true
        }
    }
}

@Composable
fun Greeting(name: String, modifier: Modifier = Modifier) {
    Text(
        text = "Hello $name!",
        modifier = modifier
    )
}

@Preview(showBackground = true)
@Composable
fun GreetingPreview() {
    InvestAssistantTheme {
        Greeting("Android")
    }
}
