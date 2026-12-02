package com.example.investassistant.ui.activity

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.example.investassistant.ui.compose.memo.MemoEditScreen
import com.example.investassistant.ui.memo.MemoViewModel

/** 备忘编辑页：独立 Activity，避免编辑被 Tab 切换/手势误关销毁 */
class MemoEditActivity : ComponentActivity() {

    companion object {
        const val EXTRA_MEMO_ID = "extra_memo_id"
    }

    private val viewModel: MemoViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val memoId = intent?.getStringExtra(EXTRA_MEMO_ID)
        val memo = memoId?.let { id -> viewModel.memos.find { it.id == id } }
        if (memoId != null && memo == null) {
            // 条目不存在（例如已被删除），直接结束
            finish()
            return
        }
        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MemoEditScreen(
                        memo = memo,
                        tags = viewModel.tags,
                        onClose = { finish() },
                        onSave = { m ->
                            if (memoId == null) viewModel.addMemo(m) else viewModel.updateMemo(m)
                            setResult(RESULT_OK)
                            finish()
                        },
                        onDelete = { m ->
                            viewModel.deleteMemo(m.id)
                            setResult(RESULT_OK)
                            finish()
                        },
                        onRestart = { m ->
                            viewModel.restartMemo(m)
                            setResult(RESULT_OK)
                            finish()
                        }
                    )
                }
            }
        }
    }
}
