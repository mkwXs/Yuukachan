package com.smartledger.prototype

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

private val homeVoiceClips = listOf(R.raw.voice_home_1, R.raw.voice_home_2, R.raw.voice_home_3)

@Composable
internal fun YuukaMascot(@DrawableRes drawable: Int, modifier: Modifier, description: String? = null) {
    Image(painterResource(drawable), description, modifier, contentScale = ContentScale.Fit)
}

@Composable
internal fun CyberPanel(modifier: Modifier = Modifier, bright: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(11.dp)
    Column(modifier.shadow(if (bright) 6.dp else 0.dp, shape, ambientColor = Color(0xFF8CCCF0), spotColor = Color(0xFF8CCCF0))
        .clip(shape).background(Brush.linearGradient(listOf(Color(0xFFEDF8FF), MaterialTheme.colorScheme.surface)))
        .border(BorderStroke(1.dp, if (bright) Color(0xFF91CDED) else MaterialTheme.colorScheme.outlineVariant), shape)
        .padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

internal data class ClosureHomeActions(
    val manual: () -> Unit, val pending: () -> Unit, val importBills: () -> Unit,
    val refunds: () -> Unit, val budget: () -> Unit, val statistics: () -> Unit,
    val categories: () -> Unit, val wallet: () -> Unit, val calendar: () -> Unit,
    val transfer: () -> Unit, val settings: () -> Unit, val bills: () -> Unit
)

@Composable
internal fun ClosureDashboard(
    entries: List<DatedLedgerEntry>, today: LocalDate, history: LedgerHistory,
    actions: ClosureHomeActions, pendingCount: Int, recognitionEnabled: Boolean,
    listenerReady: Boolean, checkoutEnabled: Boolean, checkoutReady: Boolean, onRetry: () -> Unit
) {
    val voice = rememberClosureVoice()
    val month = remember(entries, today) { ledgerTotals(ledgerPeriodEntries(entries, YearMonth.from(today), false)) }
    val previous = remember(entries, today) { ledgerTotals(ledgerPeriodEntries(entries, YearMonth.from(today).minusMonths(1), false)) }
    val ready = history is LedgerHistory.Loaded
    fun amount(value: Long) = when {
        !ready -> "—"
        value < 0L -> "−¥${formatAmountMinor(-value)}"
        else -> "¥${formatAmountMinor(value)}"
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.fillMaxWidth().height(94.dp)) {
            CyberPanel(Modifier.fillMaxWidth().height(86.dp).align(Alignment.BottomCenter), bright = true) {
                Text("你好呀，老师！", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("今天也要好好记账哦！", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
            YuukaMascot(
                R.drawable.yuuka_abacus,
                Modifier.size(110.dp).align(Alignment.BottomEnd).clickable(
                    role = Role.Button,
                    onClickLabel = "播放语音",
                ) {
                    voice.play(homeVoiceClips.random())
                },
                description = "优香",
            )
        }
        when (history) {
            LedgerHistory.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            LedgerHistory.Unavailable -> CyberPanel { Text("无法读取本机账单"); OutlinedButton(onRetry) { Text("重新加载") } }
            else -> Unit
        }
        CyberPanel(Modifier.fillMaxWidth().clickable(onClick = actions.bills)) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("本月支出", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                Text(amount(month.expense), fontSize = 31.sp, fontWeight = FontWeight.ExtraBold)
                val comparison = if (!ready || previous.expense <= 0L) "${today.year}年${today.monthValue}月 · 已确认账单" else {
                    val ratio = (month.expense.toDouble() / previous.expense - 1) * 100
                    "较上月 ${if (ratio >= 0) "+" else ""}${String.format(Locale.CHINA, "%.1f", ratio)}%"
                }
                Text(comparison, color = MaterialTheme.colorScheme.secondary, fontSize = 11.sp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CyberPanel(Modifier.weight(1f)) { Text("本月收入", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp); Text(amount(month.income), fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            CyberPanel(Modifier.weight(1f)) { Text("本月结余", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp); Text(amount(month.income - month.expense), fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HomeAction("手动记账", "bill", actions.manual, Modifier.weight(1f).fillMaxHeight())
            HomeAction("自动记账", "receipt", actions.pending, Modifier.weight(1f).fillMaxHeight(), true)
            HomeAction("账单导入", "import", actions.importBills, Modifier.weight(1f).fillMaxHeight())
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HomeAction("退款记录", "refund", actions.refunds, Modifier.weight(1f).fillMaxHeight())
            HomeAction("预算管理", "budget", actions.budget, Modifier.weight(1f).fillMaxHeight())
            HomeAction("统计分析", "statistics", actions.statistics, Modifier.weight(1f).fillMaxHeight())
        }
        }
        CyberPanel(Modifier.fillMaxWidth().clickable(onClick = actions.settings)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val anyEnabled = recognitionEnabled || checkoutEnabled
                    val anyReady = (recognitionEnabled && listenerReady) || (checkoutEnabled && checkoutReady)
                    Text(when { !anyEnabled -> "自动识别未开启"; anyReady -> "自动识别已开启"; else -> "识别已开启 · 等待服务连接" }, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("通知识别 ${if (recognitionEnabled) "开" else "关"} · 页面识别 ${if (checkoutEnabled) "开" else "关"} · 管理", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
                }
                YuukaMascot(R.drawable.yuuka_seated, Modifier.size(60.dp))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(actions.pending) { Text("待确认${if (pendingCount > 0) " · $pendingCount" else ""}") }
            TextButton(actions.bills) { Text("全部账单 →") }
        }
        Text("账本工具", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HomeAction("分类管理", "categories", actions.categories, Modifier.weight(1f))
            HomeAction("钱包资产", "wallet", actions.wallet, Modifier.weight(1f))
            HomeAction("收支日历", "calendar", actions.calendar, Modifier.weight(1f))
        }
        OutlinedButton(actions.transfer, Modifier.fillMaxWidth(), shape = RoundedCornerShape(9.dp)) { Text("账户转账") }
        if (ready) HomeSpendingTrend(entries, today)
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun HomeAction(label: String, icon: String, onClick: () -> Unit, modifier: Modifier, highlighted: Boolean = false) {
    val shape = RoundedCornerShape(10.dp)
    Surface(onClick = onClick, modifier = modifier.heightIn(min = 96.dp).then(if (highlighted) Modifier.shadow(5.dp, shape, spotColor = Color(0xFF8CCCF0), ambientColor = Color(0xFF8CCCF0)) else Modifier),
        shape = shape, color = if (highlighted) Color(0xFFDDF2FF) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (highlighted) 1.5.dp else 1.dp, if (highlighted) Color(0xFF73BDE6) else MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.fillMaxHeight().padding(horizontal = 5.dp, vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
            CyberGlyph(icon, Modifier.size(27.dp), MaterialTheme.colorScheme.primary)
            Text(label, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Icons extend the project's existing Canvas icon system; not raster substitutes. */
@Composable
internal fun CyberGlyph(name: String, modifier: Modifier = Modifier.size(24.dp), tint: Color = MaterialTheme.colorScheme.primary) {
    Canvas(modifier) {
        val u = size.minDimension / 24f
        fun p(x: Float, y: Float) = Offset(x * u, y * u)
        fun line(x: Float, y: Float, a: Float, b: Float) = drawLine(tint, p(x,y), p(a,b), 1.6f*u)
        when (name) {
            "notification" -> {
                val bell = Path().apply { moveTo(5*u,17*u); lineTo(7*u,14*u); lineTo(7*u,9*u); cubicTo(7*u,2*u,17*u,2*u,17*u,9*u); lineTo(17*u,14*u); lineTo(19*u,17*u); close() }
                drawPath(bell,tint,style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u)); line(10f,20f,14f,20f)
            }
            "statistics" -> { line(4f,21f,21f,21f); line(6f,17f,6f,11f);line(12f,17f,12f,4f);line(18f,17f,18f,8f) }
            "categories" -> { for(x in listOf(4f,14f)) for(y in listOf(4f,14f)) drawRect(tint,p(x,y),androidx.compose.ui.geometry.Size(6*u,6*u),style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u)) }
            "profile" -> { drawCircle(tint,4*u,p(12f,7f),style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u)); drawArc(tint,180f,180f,false,p(4f,13f),androidx.compose.ui.geometry.Size(16*u,14*u),style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u)) }
            "receipt" -> { for(x in listOf(3f,17f)) { line(x,3f,x+4f,3f);line(x,21f,x+4f,21f) };line(3f,3f,3f,7f);line(21f,3f,21f,7f);line(3f,17f,3f,21f);line(21f,17f,21f,21f);line(8f,10f,16f,10f);line(8f,14f,16f,14f) }
            "refund" -> { line(5f,7f,17f,7f);line(5f,7f,9f,3f);line(5f,7f,9f,11f);line(17f,7f,20f,12f);line(20f,12f,17f,19f);line(17f,19f,7f,19f) }
            "calendar", "budget" -> { drawRect(tint,p(5f,5f),androidx.compose.ui.geometry.Size(14*u,16*u),style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u));line(5f,9f,19f,9f);line(8f,3f,8f,7f);line(16f,3f,16f,7f); if(name=="budget") {drawCircle(tint,3*u,p(12f,15f),style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u))} }
            "wallet" -> { drawRect(tint,p(3f,6f),androidx.compose.ui.geometry.Size(18*u,14*u),style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u));line(3f,10f,21f,10f);line(15f,15f,19f,15f) }
            "import" -> { drawRect(tint,p(5f,3f),androidx.compose.ui.geometry.Size(14*u,18*u),style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u));line(8f,10f,16f,10f);line(12f,7f,12f,16f);line(9f,13f,12f,16f);line(12f,16f,15f,13f) }
            else -> { line(5f,18f,17f,4f);line(17f,4f,21f,8f);line(21f,8f,9f,21f);line(9f,21f,4f,21f);line(4f,21f,5f,18f) }
        }
    }
}

@Composable
internal fun ClosureReviewAccent() {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.app_name), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text("优香帮你核对这一笔", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
        YuukaMascot(R.drawable.yuuka_abacus, Modifier.size(78.dp))
    }
}

@Composable
internal fun ClosureSettingsHeader() {
    CyberPanel(Modifier.fillMaxWidth(), bright = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            YuukaMascot(R.drawable.yuuka_abacus, Modifier.size(72.dp))
            Column(Modifier.padding(start = 10.dp)) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("${BuildConfig.VERSION_NAME} · 优香主题", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
        }
    }
}

@Composable
internal fun ClosureSettingsLink(title: String, detail: String, icon: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(9.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CyberGlyph(icon, Modifier.size(22.dp))
            Text(title, Modifier.weight(1f), fontSize = 14.sp)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
            Text("›", color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
internal fun ClosureSplash() {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(14.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(23.dp))) {
            Column(Modifier.fillMaxSize().padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Image(painterResource(R.drawable.ic_yuukachan), null, Modifier.size(80.dp))
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.app_name), fontSize = 33.sp, fontWeight = FontWeight.ExtraBold)
                Text("— 智能记账助手 —", Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp)
                YuukaMascot(R.drawable.yuuka_abacus, Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 345.dp).padding(vertical = 14.dp))
                Text("正在启动…", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp), color = MaterialTheme.colorScheme.secondary, trackColor = MaterialTheme.colorScheme.surfaceVariant)
            }
        }
    }
}
