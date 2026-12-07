package com.example.investassistant.ui.macro

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MacroUiState(
    val data: MacroData? = null,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val error: String? = null,
    val lastUpdated: Long = 0L
)

/**
 * 宏观数据 ViewModel：
 * - 进入页面先展示本地缓存，缓存超过 6 小时或手动刷新时请求网络
 * - 网络失败时保留缓存数据并提示错误
 */
class MacroViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = MacroRepository(application)

    var uiState by mutableStateOf(MacroUiState())
        private set

    init {
        load()
    }

    /** @param force true 时忽略缓存 TTL 强制刷新 */
    fun load(force: Boolean = false) {
        if (uiState.loading || uiState.refreshing) return
        val current = uiState.data
        if (current != null && !force && repository.isCacheFresh(current)) return

        if (current == null) {
            // 首次进入：IO 线程读缓存，展示后按需刷新
            uiState = uiState.copy(loading = true, error = null)
            viewModelScope.launch {
                val cached = withContext(Dispatchers.IO) { repository.loadCache() }
                if (cached != null) {
                    uiState = uiState.copy(data = cached, lastUpdated = cached.fetchedAt)
                    if (!force && repository.isCacheFresh(cached)) {
                        uiState = uiState.copy(loading = false)
                        return@launch
                    }
                }
                refreshFromNetwork()
            }
        } else {
            uiState = uiState.copy(refreshing = true, error = null)
            viewModelScope.launch { refreshFromNetwork() }
        }
    }

    private suspend fun refreshFromNetwork() {
        val result = try {
            repository.fetchAll()
        } catch (e: Exception) {
            null
        }
        uiState = if (result == null || result.data.series.isEmpty()) {
            uiState.copy(
                loading = false,
                refreshing = false,
                error = "刷新失败：网络异常" + if (uiState.data != null) "，当前展示本地缓存数据" else ""
            )
        } else {
            uiState.copy(
                data = result.data,
                loading = false,
                refreshing = false,
                lastUpdated = result.data.fetchedAt,
                error = if (result.failed.isEmpty()) null
                else "部分数据获取失败：" + result.failed.joinToString("、")
            )
        }
    }
}
