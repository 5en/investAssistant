package com.example.investassistant.ui.macro

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

// 与宏观 tab 一致：A 股习惯红涨绿跌，中性灰，阶段橙
private val HBullRed = Color(0xFFD32F2F)
private val HBearGreen = Color(0xFF2E7D32)
private val HNeutralGray = Color(0xFF9E9E9E)
private val HOrange = Color(0xFFFB8C00)

private const val EVENT_PREVIEW_COUNT = 12

/**
 * 历史统计 · 系统可靠性（主界面「统计」Tab 内容）：
 * 上半部 = 严格回测（assets/macro_history.json，现行规则 2019-10 起连续重演，四指数各一套净值）；
 * 下半部 = 实盘跟踪（每次打开自动拉取 backend/live_track.json，失败显示本地缓存）。
 * 页顶指数切换（沪深300 / 中证500 / 中证1000 / 科创100）同时作用于回测与实盘：
 * 策略信号/阶段/建议份数仍按沪深300 + 宏观规则计算，只切换买入指数；
 * 口径：策略日收益 = 前一日建议份数/30 × 所选指数当日涨跌，不含利息、股息、成本。
 */
@Composable
fun MacroHistoryScreen() {
    val context = LocalContext.current
    val repo = remember { MacroHistoryRepository(context) }
    var loaded by remember { mutableStateOf(false) }
    var data by remember { mutableStateOf<ReliabilityData?>(null) }
    var live by remember { mutableStateOf<LiveTrackState?>(null) }
    var indexIdx by rememberSaveable { mutableIntStateOf(0) }
    var windowIdx by rememberSaveable { mutableIntStateOf(0) }
    var eventsExpanded by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        data = withContext(Dispatchers.IO) { repo.loadBundled() }
        loaded = true
    }
    LaunchedEffect(Unit) {
        live = repo.loadLive()
    }

    val indices = data?.indices.orEmpty()
    val safeIndexIdx = if (indices.isEmpty()) 0 else indexIdx.coerceIn(0, indices.size - 1)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("历史统计 · 系统可靠性", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("按建议仓位操作的模拟收益 + 实盘跟踪 · 四指数可切换 · 30 份制", fontSize = 10.sp, color = HNeutralGray)
            }
        }
        if (loaded && indices.isNotEmpty()) {
            IndexChips(
                indices = indices,
                selectedIdx = safeIndexIdx,
                onSelect = {
                    if (it != safeIndexIdx) {
                        indexIdx = it
                        windowIdx = 0
                        eventsExpanded = false
                    }
                },
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp)
            )
        }
        when {
            !loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            }
            data == null -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    "未找到历史统计数据（assets/macro_history.json）。\n请先运行 backend/export_reliability.py 后重新打包。",
                    fontSize = 12.sp, lineHeight = 18.sp, color = HNeutralGray
                )
            }
            indices.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("历史统计数据为空（indices 缺失）。请重新运行 backend/export_reliability.py。", fontSize = 12.sp, color = HNeutralGray)
            }
            else -> HistoryContent(
                data = data!!,
                index = indices[safeIndexIdx],
                live = live,
                windowIdx = windowIdx,
                onSelectWindow = { windowIdx = it },
                eventsExpanded = eventsExpanded,
                onToggleEvents = { eventsExpanded = !eventsExpanded }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IndexChips(
    indices: List<IndexBacktest>,
    selectedIdx: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        indices.forEachIndexed { i, idx ->
            FilterChip(
                selected = i == selectedIdx,
                onClick = { onSelect(i) },
                label = { Text(idx.name, fontSize = 11.sp) }
            )
        }
    }
}

@Composable
private fun historyCardColors() = CardDefaults.cardColors(
    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
)

@Composable
private fun HistoryContent(
    data: ReliabilityData,
    index: IndexBacktest,
    live: LiveTrackState?,
    windowIdx: Int,
    onSelectWindow: (Int) -> Unit,
    eventsExpanded: Boolean,
    onToggleEvents: () -> Unit
) {
    val benchName = index.name
    val daily = index.daily.orEmpty()
    val windows = index.windows.orEmpty()
    val selectedWindow = windows.getOrNull(windowIdx - 1)
    val summary = selectedWindow?.summary ?: index.overall
    val slice = remember(windowIdx, daily) {
        if (selectedWindow == null) daily
        else daily.filter {
            it.d >= (selectedWindow.start ?: "") && it.d <= (selectedWindow.end ?: "9999-12-31")
        }
    }
    val events = index.events.orEmpty()
    val visibleEvents = if (eventsExpanded) events else events.take(EVENT_PREVIEW_COUNT)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                "严格回测按每日建议份数买入${benchName} 的模拟结果，加上定时任务上线以来的实盘跟踪。" +
                    "策略信号、阶段与建议份数仍按沪深300 + 宏观规则计算，只切换买入指数；口径见页末。",
                fontSize = 10.sp, lineHeight = 15.sp, color = HNeutralGray
            )
        }
        item { WindowChips(windows, windowIdx, onSelectWindow) }
        item {
            OverviewCard(
                summary,
                "总览 · " + (if (selectedWindow == null) "全期" else selectedWindow.label ?: ""),
                benchName
            )
        }
        item {
            Card(colors = historyCardColors()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("净值曲线（起点 = 100）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    EquityChart(slice, benchName, Modifier.fillMaxWidth().height(190.dp))
                }
            }
        }
        item {
            Card(colors = historyCardColors()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("仓位曲线（建议份数 / 30，四指数共用）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    PartsChart(slice, Modifier.fillMaxWidth().height(110.dp))
                }
            }
        }
        item { WindowsTable(windows, index.overall, benchName) }
        item { YearlyTable(index.yearly.orEmpty(), benchName) }
        item { ReliabilityCard(index.reliability, benchName) }

        item { SectionTitle("调仓事件明细（${events.size} 条）") }
        if (events.isEmpty()) {
            item { Text("无调仓事件", fontSize = 11.sp, color = HNeutralGray) }
        } else {
            items(visibleEvents, key = { (it.d ?: "") + "_" + it.from + "_" + it.to }) { ev ->
                EventRow(ev)
            }
            if (events.size > EVENT_PREVIEW_COUNT) {
                item {
                    TextButton(onClick = onToggleEvents) {
                        Text(if (eventsExpanded) "收起" else "展开全部 ${events.size} 条", fontSize = 12.sp)
                    }
                }
            }
        }

        item { FootnoteCard(data, index) }
        item { HorizontalDivider(Modifier.padding(vertical = 2.dp)) }
        item { SectionTitle("实盘跟踪（定时任务上线以来）· ${benchName}") }
        item { LiveTrackCard(live, index) }
    }
}

// ============ 基础组件 ============

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun WindowChips(windows: List<ReliabilityWindow>, selectedIdx: Int, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = selectedIdx == 0,
                onClick = { onSelect(0) },
                label = { Text("全部", fontSize = 11.sp) }
            )
            windows.getOrNull(0)?.let { w ->
                FilterChip(
                    selected = selectedIdx == 1,
                    onClick = { onSelect(1) },
                    label = { Text((w.label ?: "").replace(" ~ ", "~"), fontSize = 11.sp) }
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            windows.getOrNull(1)?.let { w ->
                FilterChip(
                    selected = selectedIdx == 2,
                    onClick = { onSelect(2) },
                    label = { Text((w.label ?: "").replace(" ~ ", "~"), fontSize = 11.sp) }
                )
            }
            windows.getOrNull(2)?.let { w ->
                FilterChip(
                    selected = selectedIdx == 3,
                    onClick = { onSelect(3) },
                    label = { Text((w.label ?: "").replace(" ~ ", "~"), fontSize = 11.sp) }
                )
            }
        }
    }
}

@Composable
private fun MetricCell(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, fontSize = 9.sp, color = HNeutralGray)
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = color)
    }
}

@Composable
private fun DataRow(
    cells: List<String>,
    weights: List<Float>,
    colors: List<Color>? = null,
    header: Boolean = false,
    fontSize: TextUnit = 10.sp
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        cells.forEachIndexed { i, cell ->
            val c = colors?.getOrNull(i)
                ?: if (header) HNeutralGray else MaterialTheme.colorScheme.onSurface
            Text(
                cell,
                modifier = Modifier.weight(weights.getOrElse(i) { 1f }),
                fontSize = fontSize,
                fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
                color = c,
                lineHeight = 13.sp
            )
        }
    }
}

// ============ 总览 ============

@Composable
private fun OverviewCard(summary: ReliabilitySummary?, title: String, benchName: String) {
    if (summary == null) return
    Card(colors = historyCardColors()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCell("策略收益", pctSigned(summary.stratRet), signColor(summary.stratRet), Modifier.weight(1f))
                MetricCell(benchName, pctSigned(summary.idxRet), signColor(summary.idxRet), Modifier.weight(1f))
                MetricCell("超额", pctSigned(summary.excess), signColor(summary.excess), Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCell("年化(策略)", pctSigned(summary.annualized), signColor(summary.annualized), Modifier.weight(1f))
                MetricCell("策略最大回撤", pctPlain(summary.stratMdd), signColor(summary.stratMdd), Modifier.weight(1f))
                MetricCell("指数最大回撤", pctPlain(summary.idxMdd), signColor(summary.idxMdd), Modifier.weight(1f))
            }
            Text(
                "平均仓位 ${num1(summary.avgParts)}/30 · 调仓 ${summary.changes ?: 0} 次 · " +
                    "空仓天数 ${pctPlain(summary.emptyRatio, 0)} · 样本 ${summary.days ?: 0} 日",
                fontSize = 10.sp, color = HNeutralGray
            )
        }
    }
}

@Composable
private fun EquityChart(points: List<HistoryDailyPoint>, benchName: String, modifier: Modifier = Modifier) {
    val times = remember(points) { dayMillisMap(points) }
    val strat = remember(points) {
        points.map { MacroPoint(times[it.d] ?: 0L, it.d, it.nav.toFloat()) }
    }
    val bench = remember(points) {
        points.map { MacroPoint(times[it.d] ?: 0L, it.d, it.bench.toFloat()) }
    }
    MacroLineChart(
        lines = listOf(ChartLine(strat, HBullRed), ChartLine(bench, HNeutralGray)),
        windowStart = 0L,
        modifier = modifier,
        decimals = 1,
        normalizeStart = true,
        legend = listOf("策略" to HBullRed, benchName to HNeutralGray)
    )
}

@Composable
private fun PartsChart(points: List<HistoryDailyPoint>, modifier: Modifier = Modifier) {
    val times = remember(points) { dayMillisMap(points) }
    val parts = remember(points) {
        points.map { MacroPoint(times[it.d] ?: 0L, it.d, it.parts.toFloat()) }
    }
    MacroLineChart(
        lines = listOf(ChartLine(parts, HOrange)),
        windowStart = 0L,
        modifier = modifier,
        decimals = 0,
        legend = listOf("建议份数 / 30" to HOrange)
    )
}

// ============ 分窗口 / 年度 ============

@Composable
private fun WindowsTable(windows: List<ReliabilityWindow>, overall: ReliabilitySummary?, benchName: String) {
    Card(colors = historyCardColors()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("分窗口对比（策略 vs $benchName）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            val w = listOf(1.7f, 1f, 1f, 1f, 1f)
            DataRow(listOf("窗口", "策略", benchName, "策略回撤", "指数回撤"), w, header = true)
            HorizontalDivider()
            val onSurface = MaterialTheme.colorScheme.onSurface
            windows.forEach { win ->
                val s = win.summary ?: return@forEach
                DataRow(
                    listOf(
                        (win.label ?: "").replace(" ~ ", "~"),
                        pctSigned(s.stratRet), pctSigned(s.idxRet),
                        pctPlain(s.stratMdd), pctPlain(s.idxMdd)
                    ),
                    w,
                    colors = listOf(onSurface, signColor(s.stratRet), signColor(s.idxRet), HNeutralGray, HNeutralGray)
                )
            }
            overall?.let { s ->
                DataRow(
                    listOf(
                        "全期",
                        pctSigned(s.stratRet), pctSigned(s.idxRet),
                        pctPlain(s.stratMdd), pctPlain(s.idxMdd)
                    ),
                    w,
                    colors = listOf(onSurface, signColor(s.stratRet), signColor(s.idxRet), HNeutralGray, HNeutralGray)
                )
            }
        }
    }
}

@Composable
private fun YearlyTable(yearly: List<YearlyReturn>, benchName: String) {
    if (yearly.isEmpty()) return
    Card(colors = historyCardColors()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("年度收益", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            val w = listOf(0.8f, 1f, 1f, 1f)
            DataRow(listOf("年份", "策略", benchName, "超额"), w, header = true)
            HorizontalDivider()
            val onSurface = MaterialTheme.colorScheme.onSurface
            yearly.forEach { y ->
                val ex = if (y.stratRet != null && y.idxRet != null) y.stratRet - y.idxRet else null
                DataRow(
                    listOf(y.year.toString(), pctSigned(y.stratRet), pctSigned(y.idxRet), pctSigned(ex)),
                    w,
                    colors = listOf(onSurface, signColor(y.stratRet), signColor(y.idxRet), signColor(ex))
                )
            }
        }
    }
}

// ============ 可靠性统计 ============

@Composable
private fun ReliabilityCard(stats: ReliabilityStats?, benchName: String) {
    if (stats == null) return
    Card(colors = historyCardColors()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("可靠性统计（历史样本重叠，仅供观察，不代表未来）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            val onSurface = MaterialTheme.colorScheme.onSurface

            Text("① 各阶段快照后 · $benchName 表现", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = HOrange)
            val w1 = listOf(1.3f, 0.8f, 1f, 1f, 1f)
            DataRow(listOf("阶段", "天数", "20日均值", "60日均值", "60日胜率"), w1, header = true)
            stats.stageForward.orEmpty().forEach { sf ->
                DataRow(
                    listOf(
                        sf.stage ?: "", sf.days.toString(),
                        pctSigned(sf.avg20), pctSigned(sf.avg60), pctPlain(sf.win60, 0)
                    ),
                    w1,
                    colors = listOf(onSurface, HNeutralGray, signColor(sf.avg20), signColor(sf.avg60), HNeutralGray)
                )
            }

            Spacer(Modifier.height(6.dp))
            Text("② 鱼身确认后 · $benchName / 策略表现", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = HOrange)
            val bc = stats.bodyConfirms
            if (bc == null || bc.n == 0) {
                Text("样本期间未出现鱼身确认", fontSize = 10.sp, color = HNeutralGray)
            } else {
                Text(
                    "共 ${bc.n} 次 · 20 日：指数 ${pctSigned(bc.avgIdx20)}（胜率 ${pctPlain(bc.winIdx20, 0)}）" +
                        " / 策略 ${pctSigned(bc.avgStrat20)}（胜率 ${pctPlain(bc.winStrat20, 0)}）",
                    fontSize = 10.sp, lineHeight = 14.sp
                )
                Text(
                    "60 日：指数 ${pctSigned(bc.avgIdx60)}（胜率 ${pctPlain(bc.winIdx60, 0)}）" +
                        " / 策略 ${pctSigned(bc.avgStrat60)}（胜率 ${pctPlain(bc.winStrat60, 0)}）",
                    fontSize = 10.sp, lineHeight = 14.sp
                )
                val w2 = listOf(1.5f, 1f, 1f, 1f, 1f)
                DataRow(listOf("确认日", "指数20日", "指数60日", "策略20日", "策略60日"), w2, header = true)
                bc.events.orEmpty().forEach { e ->
                    DataRow(
                        listOf(
                            e.d ?: "", pctSigned(e.idx20), pctSigned(e.idx60),
                            pctSigned(e.strat20), pctSigned(e.strat60)
                        ),
                        w2,
                        colors = listOf(
                            onSurface, signColor(e.idx20), signColor(e.idx60),
                            signColor(e.strat20), signColor(e.strat60)
                        )
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            Text("③ 调仓后 · $benchName 表现", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = HOrange)
            val w3 = listOf(0.8f, 0.8f, 1f, 1f, 1f)
            DataRow(listOf("方向", "次数", "20日均值", "60日均值", "20日胜率"), w3, header = true)
            stats.changeForward.orEmpty().forEach { cf ->
                DataRow(
                    listOf(
                        cf.label ?: cf.dir ?: "", cf.n.toString(),
                        pctSigned(cf.avgIdx20), pctSigned(cf.avgIdx60), pctPlain(cf.winIdx20, 0)
                    ),
                    w3,
                    colors = listOf(
                        if (cf.dir == "add") HBullRed else HBearGreen, HNeutralGray,
                        signColor(cf.avgIdx20), signColor(cf.avgIdx60), HNeutralGray
                    )
                )
            }
        }
    }
}

// ============ 调仓事件 ============

@Composable
private fun EventRow(ev: ChangeEvent) {
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(ev.d ?: "", fontSize = 11.sp, modifier = Modifier.width(80.dp))
            Text(
                "${ev.from} → ${ev.to} 份",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (ev.dir == "add") HBullRed else HBearGreen
            )
            Spacer(Modifier.weight(1f))
            Text(
                "20日 ${pctSigned(ev.idx20)} · 60日 ${pctSigned(ev.idx60)}",
                fontSize = 10.sp, color = HNeutralGray
            )
        }
        val sub = buildString {
            append("阶段 ${ev.stage ?: "—"}")
            if (!ev.notice.isNullOrBlank()) append(" · 当日通知：${ev.notice}")
        }
        Text(sub, fontSize = 9.sp, color = HNeutralGray)
    }
}

// ============ 口径脚注 ============

@Composable
private fun FootnoteCard(data: ReliabilityData, index: IndexBacktest) {
    Card(colors = historyCardColors()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("口径与风险提示", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            val lines = buildList {
                add("回测规则：${data.ruleVersion ?: "现行规则"}，${index.start ?: "—"} 起逐日重演，只用当日 07:43 前已公布的数据（无未来数据）。")
                if (!index.start.isNullOrBlank() && index.start != data.start) {
                    add("${index.name} 指数发布较晚，严格回测从其可用起点 ${index.start} 起（不使用发布前倒推数据）；分窗口按实际起点切分。")
                }
                add("策略信号、阶段与建议份数仍按沪深300 + 宏观规则计算；策略日收益 = 前一日建议份数 / 30 × ${index.name} 当日涨跌；不含现金利息、股息、交易成本与滑点。")
                add("“按邮件操作”= 每天按当日建议份数把 30 份调到目标仓位（3 份 ≈ 1 成）；基准为${index.name} 价格指数。")
                add("调仓事件 = 建议份数发生变化的日期；事件后 20/60 日涨跌（按${index.name}）从该日快照收盘起算。")
                add("历史回测不代表未来收益；阈值与权重为经验设定，数据来自公开免费接口。")
                add("生成于 ${data.generatedAt ?: "—"}，数据截至 ${data.end ?: "—"}。")
            }
            lines.forEach { line ->
                Text("· $line", fontSize = 9.sp, lineHeight = 14.sp, color = HNeutralGray)
            }
        }
    }
}

// ============ 实盘跟踪 ============

@Composable
private fun LiveTrackCard(live: LiveTrackState?, index: IndexBacktest) {
    val benchName = index.name
    if (live == null) {
        Card(colors = historyCardColors()) {
            Row(
                Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("正在拉取实盘跟踪数据…", fontSize = 11.sp, color = HNeutralGray)
            }
        }
        return
    }
    Card(colors = historyCardColors()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (live.records.isEmpty()) {
                Text(
                    live.error
                        ?: "暂无实盘记录：定时任务每日运行后会把当日建议份数写入实盘跟踪文件，首次记录生成后此处自动显示。",
                    fontSize = 11.sp, lineHeight = 16.sp, color = HNeutralGray
                )
            } else {
                val series = live.indices[index.code]
                val daily = series?.daily.orEmpty()
                val hasReturn = daily.size >= 2
                if (hasReturn) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricCell("累计策略收益", pctSigned(series?.stratRet), signColor(series?.stratRet), Modifier.weight(1f))
                        MetricCell(benchName, pctSigned(series?.idxRet), signColor(series?.idxRet), Modifier.weight(1f))
                        MetricCell("超额", pctSigned(series?.excess), signColor(series?.excess), Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricCell("策略最大回撤", pctPlain(series?.stratMdd), signColor(series?.stratMdd), Modifier.weight(1f))
                        MetricCell("平均仓位", "${num1(series?.avgParts)}/30", MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
                        MetricCell("调仓次数", series?.changes?.toString() ?: "—", MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
                    }
                } else if (series == null) {
                    Text(
                        "所选指数 $benchName 暂无实盘收盘记录（旧记录未包含该指数收盘，或当日抓取失败）；至少需要两个交易日记录才能计算收益。",
                        fontSize = 11.sp, lineHeight = 16.sp, color = HNeutralGray
                    )
                } else {
                    Text(
                        "已记录 ${series.daily.size} 条${benchName}快照（${series.firstDate ?: "—"}），至少需要两个交易日记录才能计算收益。",
                        fontSize = 11.sp, color = HNeutralGray
                    )
                }
                Text(
                    "最新建议：${live.latestStage ?: "—"}${if (live.latestHolding) "（鱼身持有期）" else ""}" +
                        " · 建议持仓 ${live.latestParts ?: 0}/30 份",
                    fontSize = 11.sp, fontWeight = FontWeight.Medium
                )
                if (hasReturn) {
                    EquityChart(daily, benchName, Modifier.fillMaxWidth().height(170.dp))
                }
                Text(
                    "记录 ${series?.firstDate ?: live.firstDate ?: "—"} ~ ${series?.lastDate ?: live.lastDate ?: "—"} · ${live.records.size} 条" +
                        " · 更新于 ${live.updatedAt ?: "—"}",
                    fontSize = 9.sp, color = HNeutralGray
                )
            }
            if (live.records.isNotEmpty()) {
                live.error?.let { Text(it, fontSize = 9.sp, color = MaterialTheme.colorScheme.error) }
            }
            Text(
                "实盘口径与回测相同：前一日建议份数/30 × ${benchName} 当日涨跌，不含利息、股息、成本。" +
                    "数据由定时任务每日写入 backend/live_track.json（含四指数收盘），每次打开本页自动拉取最新（失败时显示本地缓存）。",
                fontSize = 9.sp, lineHeight = 14.sp, color = HNeutralGray
            )
        }
    }
}

// ============ 工具 ============

private fun pctSigned(v: Double?, digits: Int = 1): String =
    if (v == null) "—" else String.format(Locale.US, "%+.${digits}f%%", v * 100)

private fun pctPlain(v: Double?, digits: Int = 1): String =
    if (v == null) "—" else String.format(Locale.US, "%.${digits}f%%", v * 100)

private fun num1(v: Double?): String =
    if (v == null) "—" else String.format(Locale.US, "%.1f", v)

private fun signColor(v: Double?): Color = when {
    v == null -> HNeutralGray
    v > 0.0 -> HBullRed
    v < 0.0 -> HBearGreen
    else -> HNeutralGray
}

private fun dayMillisMap(points: List<HistoryDailyPoint>): Map<String, Long> {
    val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    fmt.timeZone = TimeZone.getTimeZone("UTC")
    val out = HashMap<String, Long>(points.size)
    for (p in points) {
        out[p.d] = try {
            fmt.parse(p.d)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }
    return out
}
