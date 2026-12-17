package com.example.investassistant.ui.macro

import android.content.Context
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 「历史统计 · 系统可靠性」数据源：
 * 1) 严格回测：读取打包在 assets/macro_history.json 的离线数据（由 backend/export_reliability.py 生成，
 *    含沪深300 / 中证500 / 中证1000 / 科创100 四套净值，信号与建议份数共用）；
 * 2) 实盘跟踪：每次打开页面联网拉取 backend/live_track.json（jsDelivr 镜像优先、GitHub 原始地址兜底，
 *    由定时任务每日写入），无需 token；失败时退回本地上次成功缓存。实盘收益在 App 端按与回测相同的口径计算：
 *    区间策略收益 = 前一条快照的 parts/30 × 所选指数区间涨跌（close[i]/close[i-1] − 1），
 *    不含利息、股息、交易成本。
 */
class MacroHistoryRepository(private val context: Context) {

    companion object {
        private const val ASSET_NAME = "macro_history.json"
        // 实盘跟踪可切换的指数 code（与后端 LIVE_INDEXES / 导出脚本 INDEX_CONFIG 一致）
        private val INDEX_CODES = listOf("hs300", "zz500", "zz1000", "kc100")
        // 实盘快照数据源，按网络可达性排序依次尝试：
        // 1) jsDelivr CDN 镜像（国内可直连；@master 有缓存，工作流推送后会调 purge 清缓存）
        // 2) jsDelivr Fastly 节点（备用 CDN）
        // 3) GitHub 原始地址（国内常不可达，作为兜底）
        private val LIVE_URLS = listOf(
            "https://cdn.jsdelivr.net/gh/5en/investAssistant@master/backend/live_track.json",
            "https://fastly.jsdelivr.net/gh/5en/investAssistant@master/backend/live_track.json",
            "https://raw.githubusercontent.com/5en/investAssistant/master/backend/live_track.json"
        )
        private const val LIVE_CACHE_FILE = "macro_live_cache.json"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
    }

    private data class LiveCache(val fetchedAt: Long = 0L, val file: LiveTrackFile? = null)

    private val gson = Gson()

    /** 读取打包在 assets 的严格回测数据（离线） */
    fun loadBundled(): ReliabilityData? = try {
        val text = context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
        gson.fromJson(text, ReliabilityData::class.java)
    } catch (e: Exception) {
        null
    }

    /**
     * 实盘跟踪：按 LIVE_URLS 顺序联网拉最新（任一成功即止），失败退回本地缓存。
     * 每次打开历史统计页都会调用，因此定时任务产生的新记录会随下次打开自动反映。
     */
    suspend fun loadLive(): LiveTrackState = withContext(Dispatchers.IO) {
        var remote: LiveTrackFile? = null
        for (base in LIVE_URLS) {
            val sep = if (base.contains("?")) "&" else "?"
            val body = httpGet("$base${sep}t=${System.currentTimeMillis()}")
            remote = body?.let { parseLive(it) }
            if (remote != null) break
        }
        if (remote != null) {
            saveLiveCache(remote)
            computeLive(remote, fromCache = false, error = null)
        } else {
            val cached = loadLiveCache()
            if (cached?.file != null) {
                computeLive(cached.file, fromCache = true, error = "实盘数据更新失败，显示上次缓存")
            } else {
                LiveTrackState(error = "实盘数据获取失败，请稍后重试")
            }
        }
    }

    private fun parseLive(body: String): LiveTrackFile? = try {
        gson.fromJson(body, LiveTrackFile::class.java)
    } catch (e: Exception) {
        null
    }

    private fun loadLiveCache(): LiveCache? = try {
        val f = File(context.filesDir, LIVE_CACHE_FILE)
        if (!f.exists()) null else gson.fromJson(f.readText(), LiveCache::class.java)
    } catch (e: Exception) {
        null
    }

    private fun saveLiveCache(file: LiveTrackFile) {
        try {
            File(context.filesDir, LIVE_CACHE_FILE)
                .writeText(gson.toJson(LiveCache(System.currentTimeMillis(), file)))
        } catch (_: Exception) {
        }
    }

    /** 由实盘快照计算单指数逐日净值与汇总指标（与导出脚本/回测同口径，不含利息/股息/成本） */
    private fun buildIndexSeries(recs: List<LiveRecord>, code: String): LiveIndexSeries? {
        val rows = recs.mapNotNull { r ->
            val c = r.closes?.get(code) ?: if (code == "hs300") r.close else null
            if (c != null && c > 0.0) r to c else null
        }
        if (rows.isEmpty()) return null
        val daily = ArrayList<HistoryDailyPoint>(rows.size)
        var nav = 1.0
        var bench = 1.0
        var peakS = 1.0
        var mddS = 0.0
        var peakB = 1.0
        var mddB = 0.0
        for (i in rows.indices) {
            val (cur, close) = rows[i]
            if (i > 0) {
                val (prev, prevClose) = rows[i - 1]
                val idxRet = close / prevClose - 1.0
                nav *= 1.0 + prev.parts / 30.0 * idxRet
                bench *= 1.0 + idxRet
            }
            peakS = maxOf(peakS, nav)
            mddS = minOf(mddS, nav / peakS - 1.0)
            peakB = maxOf(peakB, bench)
            mddB = minOf(mddB, bench / peakB - 1.0)
            daily += HistoryDailyPoint(
                d = cur.date!!,
                nav = nav,
                bench = bench,
                parts = cur.parts,
                stage = cur.stage ?: ""
            )
        }
        val n = rows.size
        val hasReturn = n >= 2
        val parts = rows.map { it.first.parts }
        return LiveIndexSeries(
            daily = daily,
            stratRet = if (hasReturn) nav - 1.0 else null,
            idxRet = if (hasReturn) bench - 1.0 else null,
            excess = if (hasReturn) (nav - 1.0) - (bench - 1.0) else null,
            stratMdd = if (hasReturn) mddS else null,
            idxMdd = if (hasReturn) mddB else null,
            avgParts = parts.average(),
            changes = (1 until n).count { parts[it] != parts[it - 1] },
            firstDate = rows.first().first.date,
            lastDate = rows.last().first.date
        )
    }

    /** 由实盘快照计算四个指数各自的逐日净值与汇总指标（共用同一套建议份数） */
    private fun computeLive(file: LiveTrackFile, fromCache: Boolean, error: String?): LiveTrackState {
        val recs = file.records.orEmpty()
            .filter { !it.date.isNullOrBlank() }
            .associateBy { it.date!! }
            .values.sortedBy { it.date!! }
        if (recs.isEmpty()) {
            return LiveTrackState(error = error, fromCache = fromCache, updatedAt = file.updatedAt)
        }
        val byIndex = INDEX_CODES.mapNotNull { code ->
            buildIndexSeries(recs, code)?.let { code to it }
        }.toMap()
        val last = recs.last()
        return LiveTrackState(
            error = error,
            fromCache = fromCache,
            updatedAt = file.updatedAt,
            records = recs,
            indices = byIndex,
            firstDate = recs.first().date,
            lastDate = last.date,
            latestParts = last.parts,
            latestStage = last.stage,
            latestHolding = last.holding,
            latestObserved = last.observed
        )
    }

    private fun httpGet(url: String): String? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 6000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Cache-Control", "no-cache")
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            null
        } else {
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            text
        }
    } catch (e: Exception) {
        null
    }
}
