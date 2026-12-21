package com.example.investassistant.ui.macro

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 宏观数据仓库。
 *
 * 数据源：东方财富 datacenter 公开接口（无需 API key，国内直连）。
 * - 中国：PMI、CPI、M1/M2、LPR、10Y 国债收益率、两融余额、PPI
 *   —— RPT_ECONOMY_* / RPTA_WEB_RATE / RPTA_WEB_TREASURYYIELD / RPTA_RZRQ_LSHJ 系列
 * - 美国：ISM PMI、失业率、非农、联邦基金目标利率、CPI —— RPT_ECONOMICVALUE_USANEW 按 INDICATOR_ID 过滤
 * - 鱼身确认参考资产：沪深300 / 标普500 日线（腾讯主源，新浪/东财备源，失败降级；
 *   末根日线超 12 个自然日视为缺失，与后端 ASSET_STALE_DAYS 同步）
 * - 中国城镇调查失业率：国家统计局接口（部分网络环境会被 WAF 拦截；
 *   作为可选增强源，失败时静默降级，对应卡片自动隐藏）
 *
 * 缓存：filesDir/macro_cache.json，TTL 6 小时。
 */
class MacroRepository(private val context: Context) {

    companion object {
        private const val CACHE_FILE = "macro_cache.json"
        private const val CACHE_VERSION = 4
        private const val CACHE_TTL_MS = 6 * 60 * 60 * 1000L
        private const val DATACENTER = "https://datacenter-web.eastmoney.com/api/data/v1/get"
        private const val TENCENT_KLINE = "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get"
        private const val TENCENT_US_KLINE = "https://web.ifzq.gtimg.cn/appstock/app/usfqkline/get"
        private const val SINA_KLINE =
            "https://quotes.sina.cn/cn/api/json_v2.php/CN_MarketDataService.getKLineData"
        private const val SINA_US_KLINE =
            "https://stock.finance.sina.com.cn/usstock/api/jsonp_v2.php/var%20_x=/US_MinKService.getDailyK"
        private const val EM_KLINE = "https://push2his.eastmoney.com/api/qt/stock/kline/get"
        // 资产日线末根 K 线超此自然日数视为失效（覆盖春节最长约 11 天空档；与后端 ASSET_STALE_DAYS 同步）
        private const val ASSET_STALE_DAYS = 12
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
    }

    data class FetchResult(val data: MacroData, val failed: List<String>)

    private val gson = Gson()

    // ============ 缓存 ============

    fun loadCache(): MacroData? = try {
        val file = File(context.filesDir, CACHE_FILE)
        if (!file.exists()) null
        else gson.fromJson(file.readText(), MacroData::class.java)
            ?.takeIf { it.cacheVersion >= CACHE_VERSION && it.series.isNotEmpty() }
    } catch (e: Exception) {
        null
    }

    fun isCacheFresh(data: MacroData): Boolean =
        System.currentTimeMillis() - data.fetchedAt < CACHE_TTL_MS

    private fun saveCache(data: MacroData) {
        try {
            File(context.filesDir, CACHE_FILE).writeText(gson.toJson(data))
        } catch (_: Exception) {
        }
    }

    // ============ 对外入口 ============

    suspend fun fetchAll(): FetchResult = withContext(Dispatchers.IO) {
        val series = mutableListOf<MacroSeries>()
        val failed = mutableListOf<String>()

        coroutineScope {
            val cnPmiTask = async { fetchChinaPmi() }
            val cnCpiTask = async { fetchChinaCpi() }
            val cnMoneyTask = async { fetchChinaMoneySupply() }
            val cnLprTask = async { fetchChinaLpr() }
            val cnUnempTask = async { fetchChinaUnemployment() }
            val usPmiTask = async {
                fetchUsIndicator(
                    "us_pmi", "ISM 制造业 PMI", "EMG00002790",
                    referenceLine = 50f, referenceLabel = "荣枯线 50",
                    impact = "全球制造业景气影响外需与出口链，回升利好 A 股外部环境"
                )
            }
            val usUnempTask = async {
                fetchUsIndicator(
                    "us_unemployment", "失业率", "EMG00001039", unit = "%",
                    impact = "就业过热强化紧缩预期（利空）；走弱降息预期升温（利多）"
                )
            }
            val usNfpTask = async {
                fetchUsIndicator(
                    "us_nonfarm", "非农新增就业", "EMG00152118", unit = "万",
                    impact = "非农强于预期强化紧缩（利空）；弱于预期利多宽基"
                )
            }
            val usCpiTask = async {
                fetchUsIndicator(
                    "us_cpi", "CPI 同比", "EMG00000733", unit = "%",
                    referenceLine = 3f, referenceLabel = "警戒线 3%",
                    impact = "美 CPI 高企压缩降息空间，利空全球风险资产"
                )
            }
            val usRateTask = async { fetchUsFedRate() }
            val cnBondTask = async { fetchChinaBond10y() }
            val cnMarginTask = async { fetchMarginBalance() }
            val cnPpiTask = async { fetchChinaPpi() }
            val assetTask = async { fetchAssetTrends() }

            fun addSeries(name: String, result: List<MacroSeries>?) {
                if (result.isNullOrEmpty()) failed += name else series += result
            }

            fun addSingle(name: String, result: MacroSeries?) {
                if (result == null) failed += name else series += result
            }

            addSeries("中国 PMI", cnPmiTask.await())
            addSeries("中国 CPI", cnCpiTask.await())
            addSeries("中国货币供应", cnMoneyTask.await())
            addSeries("中国 LPR", cnLprTask.await())
            addSingle("中国 10Y 国债", cnBondTask.await())
            addSingle("中国两融余额", cnMarginTask.await())
            addSingle("中国 PPI", cnPpiTask.await())
            addSeries("美国 ISM PMI", usPmiTask.await())
            addSeries("美国失业率", usUnempTask.await())
            addSeries("美国非农就业", usNfpTask.await())
            addSeries("美国 CPI", usCpiTask.await())
            addSingle("美联储利率", usRateTask.await())
            // 中国失业率为可选增强数据源，失败静默降级（卡片自动隐藏）
            cnUnempTask.await()?.let { series += it }

            val assets = assetTask.await()
            if (assets.isEmpty()) failed += "资产走势"

            val data = MacroData(
                series = series,
                assets = assets,
                fetchedAt = System.currentTimeMillis()
            )
            if (data.series.isNotEmpty()) saveCache(data)
            FetchResult(data, failed)
        }
    }

    // ============ 中国（东财 RPT_ECONOMY 系列） ============

    private suspend fun fetchChinaPmi(): List<MacroSeries>? {
        val rows = parseRows(httpGet(datacenterUrl("RPT_ECONOMY_PMI", pageSize = 300))) ?: return null
        val manufacture = mutableListOf<MacroPoint>()
        val nonManufacture = mutableListOf<MacroPoint>()
        for (row in rows) {
            val time = parseDateTime(row.str("REPORT_DATE")) ?: continue
            row.num("MAKE_INDEX")?.let { manufacture.add(MacroPoint(time, monthLabel(time), it)) }
            row.num("NMAKE_INDEX")?.let { nonManufacture.add(MacroPoint(time, monthLabel(time), it)) }
        }
        if (manufacture.isEmpty()) return null
        manufacture.reverse()
        nonManufacture.reverse()
        return listOf(
            MacroSeries(
                key = "cn_pmi_mfg", region = MacroRegion.CN, title = "制造业 PMI",
                points = manufacture, referenceLine = 50f, referenceLabel = "荣枯线 50",
                impact = "回升至 50 上方利好宽基盈利预期；持续收缩压制风险偏好"
            ),
            MacroSeries(
                key = "cn_pmi_nonmfg", region = MacroRegion.CN, title = "非制造业 PMI",
                points = nonManufacture, referenceLine = 50f, referenceLabel = "荣枯线 50",
                impact = "服务业景气影响消费板块，间接影响宽基整体盈利"
            )
        )
    }

    private suspend fun fetchChinaCpi(): List<MacroSeries>? {
        val rows = parseRows(httpGet(datacenterUrl("RPT_ECONOMY_CPI", pageSize = 300))) ?: return null
        val points = rows.mapNotNull { row ->
            val time = parseDateTime(row.str("REPORT_DATE")) ?: return@mapNotNull null
            val value = row.num("NATIONAL_SAME") ?: return@mapNotNull null
            MacroPoint(time, monthLabel(time), value)
        }.sortedBy { it.time }
        if (points.isEmpty()) return null
        return listOf(
            MacroSeries(
                key = "cn_cpi", region = MacroRegion.CN, title = "CPI 同比", unit = "%",
                points = points, referenceLine = 3f, referenceLabel = "警戒线 3%",
                impact = "CPI 过快上行引发紧缩预期、压制估值；温和通胀偏利好"
            )
        )
    }

    private suspend fun fetchChinaMoneySupply(): List<MacroSeries>? {
        val rows = parseRows(httpGet(datacenterUrl("RPT_ECONOMY_CURRENCY_SUPPLY", pageSize = 300))) ?: return null
        val m2 = mutableListOf<MacroPoint>()
        val m1 = mutableListOf<MacroPoint>()
        for (row in rows) {
            val time = parseDateTime(row.str("REPORT_DATE")) ?: continue
            val label = monthLabel(time)
            row.num("BASIC_CURRENCY_SAME")?.let { m2.add(MacroPoint(time, label, it)) }
            row.num("CURRENCY_SAME")?.let { m1.add(MacroPoint(time, label, it)) }
        }
        if (m2.isEmpty()) return null
        m2.reverse()
        m1.reverse()
        return listOf(
            MacroSeries(
                key = "cn_m2", region = MacroRegion.CN, title = "M1 / M2 同比", unit = "%",
                points = m2, secondaryPoints = m1.takeIf { it.isNotEmpty() },
                primaryLabel = "M2", secondaryLabel = "M1",
                impact = "M1/M2 同比回升代表流动性宽松，通常领先宽基上行"
            )
        )
    }

    private suspend fun fetchChinaLpr(): List<MacroSeries>? {
        val rows = parseRows(
            httpGet(datacenterUrl("RPTA_WEB_RATE", sortColumn = "TRADE_DATE", pageSize = 500))
        ) ?: return null
        val lpr1y = mutableListOf<MacroPoint>()
        val lpr5y = mutableListOf<MacroPoint>()
        for (row in rows) {
            val time = parseDateTime(row.str("TRADE_DATE")) ?: continue
            val label = monthLabel(time)
            row.num("LPR1Y")?.let { lpr1y.add(MacroPoint(time, label, it)) }
            row.num("LPR5Y")?.let { lpr5y.add(MacroPoint(time, label, it)) }
        }
        if (lpr1y.isEmpty()) return null
        lpr1y.reverse()
        lpr5y.reverse()
        return listOf(
            MacroSeries(
                key = "cn_lpr", region = MacroRegion.CN, title = "LPR（贷款市场报价利率）", unit = "%",
                points = lpr1y, secondaryPoints = lpr5y.takeIf { it.isNotEmpty() },
                primaryLabel = "1Y", secondaryLabel = "5Y", stepLine = true, decimals = 2,
                impact = "下调降低贴现率与企业融资成本，利好宽基估值；上调反之"
            )
        )
    }

    private suspend fun fetchChinaBond10y(): MacroSeries? {
        val rows = parseRows(
            httpGet(datacenterUrl("RPTA_WEB_TREASURYYIELD", sortColumn = "SOLAR_DATE", pageSize = 1600))
        ) ?: return null
        val points = rows.mapNotNull { row ->
            val time = parseDateTime(row.str("SOLAR_DATE")) ?: return@mapNotNull null
            val value = row.num("EMM00166466") ?: return@mapNotNull null
            MacroPoint(time, monthLabel(time), value)
        }.sortedBy { it.time }
        if (points.isEmpty()) return null
        return MacroSeries(
            key = "cn_bond_10y", region = MacroRegion.CN, title = "10 年期国债收益率", unit = "%",
            points = points, decimals = 3,
            impact = "宽基共同贴现率：低利率抬升估值、高利率压制；是鱼头鱼尾判断的核心变量"
        )
    }

    private suspend fun fetchMarginBalance(): MacroSeries? {
        val rows = parseRows(
            httpGet(datacenterUrl("RPTA_RZRQ_LSHJ", sortColumn = "DIM_DATE", pageSize = 1600))
        ) ?: return null
        val points = rows.mapNotNull { row ->
            val time = parseDateTime(row.str("DIM_DATE")) ?: return@mapNotNull null
            val value = row.num("RZYE") ?: return@mapNotNull null
            MacroPoint(time, monthLabel(time), value / 1_000_000_000_000f)
        }.sortedBy { it.time }
        if (points.isEmpty()) return null
        return MacroSeries(
            key = "cn_margin", region = MacroRegion.CN, title = "两融余额（融资余额）", unit = "万亿",
            points = points, decimals = 2,
            impact = "杠杆扩张反映场内风险偏好；持续收缩预示去杠杆与情绪冰点"
        )
    }

    private suspend fun fetchChinaPpi(): MacroSeries? {
        val rows = parseRows(httpGet(datacenterUrl("RPT_ECONOMY_PPI", pageSize = 500))) ?: return null
        val points = rows.mapNotNull { row ->
            val time = parseDateTime(row.str("REPORT_DATE")) ?: return@mapNotNull null
            val value = row.num("BASE_SAME") ?: return@mapNotNull null
            MacroPoint(time, monthLabel(time), value)
        }.sortedBy { it.time }
        if (points.isEmpty()) return null
        return MacroSeries(
            key = "cn_ppi", region = MacroRegion.CN, title = "PPI 同比", unit = "%",
            points = points, referenceLine = 0f, referenceLabel = "零轴 0%",
            impact = "PPI 同比回升预示企业利润改善，利好顺周期与宽基盈利"
        )
    }

    // ============ 美国（东财全球宏观表，按 INDICATOR_ID 过滤） ============

    private suspend fun fetchUsIndicator(
        key: String,
        title: String,
        indicatorId: String,
        unit: String = "",
        referenceLine: Float? = null,
        referenceLabel: String? = null,
        impact: String? = null,
        decimals: Int = 1
    ): List<MacroSeries>? {
        val points = fetchUsPoints(indicatorId) ?: return null
        return listOf(
            MacroSeries(
                key = key, region = MacroRegion.US, title = title, unit = unit,
                points = points, referenceLine = referenceLine, referenceLabel = referenceLabel,
                impact = impact, decimals = decimals
            )
        )
    }

    private suspend fun fetchUsPoints(indicatorId: String): List<MacroPoint>? {
        val filter = "(INDICATOR_ID=\"$indicatorId\")"
        val rows = parseRows(
            httpGet(datacenterUrl("RPT_ECONOMICVALUE_USANEW", pageSize = 500, filter = filter))
        ) ?: return null
        val points = rows.mapNotNull { row ->
            val time = parseDateTime(row.str("REPORT_DATE")) ?: return@mapNotNull null
            val value = row.num("VALUE") ?: return@mapNotNull null
            MacroPoint(time, monthLabel(time), value)
        }.sortedBy { it.time }
        return points.takeIf { it.isNotEmpty() }
    }

    private suspend fun fetchUsFedRate(): MacroSeries? {
        val upper = fetchUsPoints("EMG00342250") ?: return null
        val lower = fetchUsPoints("EMG00358536")
        return MacroSeries(
            key = "us_fed_rate", region = MacroRegion.US, title = "联邦基金目标利率", unit = "%",
            points = upper, secondaryPoints = lower,
            primaryLabel = "上限", secondaryLabel = lower?.let { "下限" },
            stepLine = true, bandStyle = lower != null, decimals = 2,
            impact = "降息释放全球流动性（利多宽基）；加息收紧（利空）"
        )
    }

    // ============ 中国城镇调查失业率（NBS，可选源） ============

    private suspend fun fetchChinaUnemployment(): MacroSeries? {
        return try {
            val cookie = fetchNbsCookie() ?: return null
            val k1 = System.currentTimeMillis()
            val dfwds = URLEncoder.encode("""[{"wdcode":"zb","valuecode":"A0203"}]""", "UTF-8")
            val url =
                "https://data.stats.gov.cn/easyquery.htm?m=QueryData&dbcode=hgyd&rowcode=zb&colcode=sj&wds=%5B%5D&dfwds=$dfwds&k1=$k1"
            val body = httpGet(
                url,
                mapOf(
                    "Cookie" to cookie,
                    "Referer" to "https://data.stats.gov.cn/easyquery.htm?cn=A01",
                    "X-Requested-With" to "XMLHttpRequest",
                    "Accept" to "application/json, text/javascript, */*; q=0.01"
                )
            ) ?: return null
            parseNbsUnemployment(body)
        } catch (e: Exception) {
            null
        }
    }

    /** 国家统计局 WAF 需要先在首页拿到 JSESSIONID 等 Cookie */
    private fun fetchNbsCookie(): String? = try {
        val conn = URL("https://data.stats.gov.cn/easyquery.htm?cn=A01").openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 10000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.connect()
        val cookies = conn.headerFields.entries
            .filter { it.key?.equals("Set-Cookie", ignoreCase = true) == true }
            .flatMap { it.value }
            .mapNotNull { it.substringBefore(";").takeIf { c -> c.contains("=") } }
        conn.inputStream.close()
        conn.disconnect()
        cookies.joinToString("; ").takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        null
    }

    private fun parseNbsUnemployment(body: String): MacroSeries? {
        val root = JsonParser.parseString(body).asJsonObject
        val returndata = root.getAsJsonObject("returndata") ?: return null

        // zb 维度：指标代码 -> 指标名称
        val zbNames = mutableMapOf<String, String>()
        returndata.getAsJsonArray("wdnodes")?.forEach { wd ->
            val wdObj = wd.asJsonObject
            if (wdObj.str("wdcode") == "zb") {
                wdObj.getAsJsonArray("nodes")?.forEach { n ->
                    val node = n.asJsonObject
                    val code = node.str("code") ?: return@forEach
                    zbNames[code] = node.str("name") ?: code
                }
            }
        }

        val points = mutableListOf<MacroPoint>()
        returndata.getAsJsonArray("datanodes")?.forEach { dn ->
            val obj = dn.asJsonObject
            val code = obj.str("code") ?: return@forEach // 形如 zb.A020301_sj.202411
            val parts = code.split("_sj.")
            if (parts.size != 2) return@forEach
            val zbCode = parts[0].removePrefix("zb.")
            val itemName = zbNames[zbCode] ?: return@forEach
            if (itemName.trim() != "全国城镇调查失业率") return@forEach
            val time = parseCompactMonth(parts[1]) ?: return@forEach
            val value = obj.getAsJsonObject("data")?.num("data") ?: return@forEach
            points.add(MacroPoint(time, monthLabel(time), value))
        }
        if (points.isEmpty()) return null
        points.sortBy { it.time }
        return MacroSeries(
            key = "cn_unemployment", region = MacroRegion.CN, title = "城镇调查失业率", unit = "%",
            points = points.takeLast(120),
            impact = "失业率上行压制消费与风险偏好；改善则利好宽基"
        )
    }

    // ============ 鱼身确认参考资产（中美宽基日线） ============

    private suspend fun fetchAssetTrends(): List<AssetTrend> = coroutineScope {
        val cnTask = async { fetchCnAssetTrend() }
        val usTask = async { fetchUsAssetTrend() }
        listOfNotNull(cnTask.await(), usTask.await())
    }

    /** 中国：沪深300 日线（腾讯主源 → 新浪备源 → 东财第三源） */
    private suspend fun fetchCnAssetTrend(): AssetTrend? {
        val trades = freshTrades(tencentKline("$TENCENT_KLINE?param=sh000300,day,,,640,qfq", "sh000300"))
            ?: freshTrades(sinaKline("sh000300"))
            ?: freshTrades(eastmoneyKline("1.000300"))
            ?: return null
        return AssetTrend("cn_hs300", MacroRegion.CN, "沪深300", trades)
    }

    /** 美国：标普500 日线（腾讯美股主源 → 东财备源 → 新浪美股第三源；均失败则该地区鱼身确认降级） */
    private suspend fun fetchUsAssetTrend(): AssetTrend? {
        val trades = freshTrades(tencentKline("$TENCENT_US_KLINE?param=usINX,day,,,640,qfq", "usINX"))
            ?: freshTrades(eastmoneyKline("100.SPX"))
            ?: freshTrades(sinaUsKline(".inx"))
            ?: return null
        return AssetTrend("us_spx", MacroRegion.US, "标普500", trades)
    }

    /**
     * 新鲜度校验（与后端 _fresh_trades 同步）：末根日线距今天超 ASSET_STALE_DAYS 视为缺失，
     * 返回 null 后走「参考资产数据不足」路径（已持有鱼身时 UI 显示冻结语义）。
     */
    private fun freshTrades(trades: List<AssetTrade>?): List<AssetTrade>? {
        if (trades.isNullOrEmpty()) return null
        val latest = trades.maxOf { it.time }
        fun startOfDay(ms: Long): Long = Calendar.getInstance().apply {
            timeInMillis = ms
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val ageDays = ((startOfDay(System.currentTimeMillis()) - startOfDay(latest)) / 86_400_000L).toInt()
        return if (ageDays > ASSET_STALE_DAYS) null else trades
    }

    /** 腾讯日 K：数组格式 [日期, 开, 收, 高, 低, 成交量] */
    private fun tencentKline(url: String, code: String): List<AssetTrade>? {
        val body = httpGet(url) ?: return null
        return try {
            val node = JsonParser.parseString(body).asJsonObject
                .getAsJsonObject("data")?.getAsJsonObject(code) ?: return null
            val arr = node.getAsJsonArray("day") ?: node.getAsJsonArray("qfqday") ?: return null
            arr.mapNotNull { el ->
                val parts = el.asJsonArray
                if (parts.size() < 6) return@mapNotNull null
                val time = parseDay(parts[0].asString) ?: return@mapNotNull null
                val close = parts[2].asString.toFloatOrNull() ?: return@mapNotNull null
                val volume = parts[5].asString.toFloatOrNull() ?: 0f
                AssetTrade(time, close, volume)
            }.takeIf { it.size >= 150 }
        } catch (e: Exception) {
            null
        }
    }

    /** 新浪日 K（备源） */
    private fun sinaKline(symbol: String): List<AssetTrade>? {
        val body = httpGet("$SINA_KLINE?symbol=$symbol&scale=240&datalen=640") ?: return null
        return try {
            JsonParser.parseString(body).asJsonArray.mapNotNull { el ->
                val obj = el.asJsonObject
                val time = parseDay(obj.str("day")) ?: return@mapNotNull null
                val close = obj.str("close")?.toFloatOrNull() ?: return@mapNotNull null
                val volume = obj.str("volume")?.toFloatOrNull() ?: 0f
                AssetTrade(time, close, volume)
            }.takeIf { it.size >= 150 }
        } catch (e: Exception) {
            null
        }
    }

    /** 新浪美股日 K（第三备源，JSONP）：取 [ 与 ] 之间数组，字段 d 日期 / c 收盘 / v 成交量 */
    private fun sinaUsKline(symbol: String): List<AssetTrade>? {
        val body = httpGet("$SINA_US_KLINE?symbol=$symbol") ?: return null
        return try {
            val start = body.indexOf('[')
            val end = body.lastIndexOf(']')
            if (start < 0 || end <= start) return null
            JsonParser.parseString(body.substring(start, end + 1)).asJsonArray.mapNotNull { el ->
                val obj = el.asJsonObject
                val time = parseDay(obj.str("d")) ?: return@mapNotNull null
                val close = obj.str("c")?.toFloatOrNull() ?: return@mapNotNull null
                val volume = obj.str("v")?.toFloatOrNull() ?: 0f
                AssetTrade(time, close, volume)
            }.takeLast(640).takeIf { it.size >= 150 }
        } catch (e: Exception) {
            null
        }
    }

    /** 东财日 K（备源）：fields2=f51,f53,f56 → 日期,收盘价,成交量 */
    private fun eastmoneyKline(secid: String): List<AssetTrade>? {
        val url = "$EM_KLINE?secid=$secid&fields1=f1,f2&fields2=f51,f53,f56" +
            "&klt=101&fqt=1&beg=20230101&end=20500101&lmt=800"
        val body = httpGet(url) ?: return null
        return try {
            val arr = JsonParser.parseString(body).asJsonObject
                .getAsJsonObject("data")?.getAsJsonArray("klines") ?: return null
            arr.mapNotNull { el ->
                val parts = el.asString.split(",")
                if (parts.size < 3) return@mapNotNull null
                val time = parseDay(parts[0]) ?: return@mapNotNull null
                val close = parts[1].toFloatOrNull() ?: return@mapNotNull null
                val volume = parts[2].toFloatOrNull() ?: 0f
                AssetTrade(time, close, volume)
            }.takeIf { it.size >= 150 }
        } catch (e: Exception) {
            null
        }
    }

    // ============ 网络与解析工具 ============

    private fun httpGet(url: String, extraHeaders: Map<String, String> = emptyMap()): String? {
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 12000
            conn.readTimeout = 12000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Referer", "https://data.eastmoney.com/")
            extraHeaders.forEach { (k, v) -> conn.setRequestProperty(k, v) }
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

    private fun datacenterUrl(
        reportName: String,
        sortColumn: String = "REPORT_DATE",
        pageSize: Int = 500,
        filter: String? = null
    ): String {
        val sb = StringBuilder(DATACENTER)
        sb.append("?reportName=").append(reportName)
        sb.append("&columns=ALL&pageNumber=1&pageSize=").append(pageSize)
        sb.append("&sortColumns=").append(sortColumn).append("&sortTypes=-1")
        if (!filter.isNullOrBlank()) {
            sb.append("&filter=").append(URLEncoder.encode(filter, "UTF-8"))
        }
        return sb.toString()
    }

    private fun parseRows(body: String?): List<JsonObject>? {
        if (body == null) return null
        return try {
            val root = JsonParser.parseString(body).asJsonObject
            if (root.get("success")?.asBoolean != true) null
            else root.getAsJsonObject("result")?.getAsJsonArray("data")?.map { it.asJsonObject }
        } catch (e: Exception) {
            null
        }
    }

    private fun JsonObject.str(name: String): String? {
        val el = get(name) ?: return null
        return if (el.isJsonPrimitive) el.asString else null
    }

    private fun JsonObject.num(name: String): Float? {
        val el = get(name) ?: return null
        if (!el.isJsonPrimitive) return null
        return try {
            el.asFloat
        } catch (e: Exception) {
            null
        }
    }

    // 注意：SimpleDateFormat 非线程安全，多个 fetch 并发执行，统一在函数内新建
    private fun parseDateTime(raw: String?): Long? = try {
        raw?.let { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).parse(it)?.time }
    } catch (e: Exception) {
        null
    }

    private fun parseDay(raw: String?): Long? = try {
        raw?.let { SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).parse(it)?.time }
    } catch (e: Exception) {
        null
    }

    private fun parseCompactMonth(raw: String): Long? = try {
        if (raw.length == 6) {
            val year = raw.substring(0, 4).toInt()
            val month = raw.substring(4, 6).toInt() - 1
            Calendar.getInstance().apply {
                clear()
                set(year, month, 1)
            }.timeInMillis
        } else null
    } catch (e: Exception) {
        null
    }

    private fun monthLabel(time: Long): String =
        SimpleDateFormat("yyyy-MM", Locale.CHINA).format(Date(time))
}
