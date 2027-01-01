package com.rtk.crawler

import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import java.io.File
import java.util.Locale

private val Ink = Color(0xFFFFFFFF)
private val Muted = Color(0xFFD5DCFF)
private val Accent = Color(0xFF8FB4FF)
private val StopInk = Color(0xFFFFD6E6)
private val BadgeInk = Color(0xFFFFF0B8)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 允许截图/录屏；通过界面内隐私遮罩隐藏手机号与密码
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.statusBarColor = AndroidColor.TRANSPARENT
        setContent {
            MaterialTheme {
                RtkLiquidGlassScreen()
            }
        }
    }
}

private fun dirSizeBytes(dir: File): Long {
    if (!dir.exists()) return 0L
    if (dir.isFile) return dir.length()
    val children = dir.listFiles() ?: return 0L
    var total = 0L
    for (c in children) total += dirSizeBytes(c)
    return total
}

private fun deleteDirChildren(dir: File): Int {
    if (!dir.exists()) return 0
    var count = 0
    val children = dir.listFiles() ?: return 0
    for (c in children) {
        if (c.isDirectory) count += deleteDirChildren(c)
        if (c.delete()) count++
    }
    return count
}

@Composable
private fun RtkLiquidGlassScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("rtk_prefs", Context.MODE_PRIVATE) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var account by remember { mutableStateOf(prefs.getString("account", "") ?: "") }
    var password by remember { mutableStateOf("") }
    var pages by remember { mutableStateOf(prefs.getString("pages", "1") ?: "1") }
    var maxPublish by remember {
        mutableStateOf(prefs.getString("max_publish", Cfg.MAX_PUBLISH_PER_DAY.toString()) ?: "10")
    }
    var skipKeywords by remember { mutableStateOf(prefs.getString("skip_keywords", "") ?: "") }
    var proxy by remember { mutableStateOf(prefs.getString("proxy", "") ?: "") }
    var autoPublish by remember { mutableStateOf(prefs.getBoolean("publish", false)) }
    var accountHidden by remember { mutableStateOf(prefs.getBoolean("hide_account", true)) }
    var passwordHidden by remember { mutableStateOf(true) }
    var statusText by remember { mutableStateOf("待机中 · 可截图脱敏") }

    // 实时仪表盘统计
    var todayPublished by remember { mutableIntStateOf(0) }
    var failedCount by remember { mutableIntStateOf(0) }
    var cacheMb by remember { mutableStateOf("0.0 MB") }

    fun refreshStats() {
        try {
            val db = Db(context)
            todayPublished = db.quotaGet("publish")
            failedCount = db.countByStatus("failed") + db.countByStatus("duplicate")
            db.close()
        } catch (_: Exception) {}
        val bytes = dirSizeBytes(File(context.filesDir, "media"))
        cacheMb = String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    val logs = remember { mutableStateListOf<String>() }
    val scrollState = rememberScrollState()
    val logScrollState = rememberScrollState()

    LaunchedEffect(Unit) {
        refreshStats()
    }

    DisposableEffect(Unit) {
        Logger.setListener { line ->
            mainHandler.post {
                logs.add(line)
                if (logs.size > 300) {
                    logs.removeAt(0)
                }
                if (line.contains("已发布") || line.contains("已自动清理") || line.contains("任务结束")) {
                    refreshStats()
                }
            }
        }
        onDispose {
            Logger.setListener(null)
        }
    }

    LaunchedEffect(logs.size) {
        logScrollState.animateScrollTo(logScrollState.maxValue)
    }

    fun sanitize(line: String): String {
        val acc = account.trim()
        return if (accountHidden && acc.length >= 6 && line.contains(acc)) {
            val masked = acc.take(3) + "****" + acc.takeLast(2)
            line.replace(acc, masked)
        } else {
            line
        }
    }

    // 底层高饱和极光虹彩背景作为 Backdrop 采样源（深色底能让液态玻璃折射与高光清晰可见）
    val backdrop = rememberLayerBackdrop {
        drawRect(Color(0xFF283058))
        drawContent()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LiquidMeshBackground(
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(backdrop)
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // ---------- 1. 顶部液态玻璃吉祥物卡片 ----------
            GlassCard(
                backdrop = backdrop,
                cornerRadius = 28.dp,
                surfaceColor = Color.White.copy(alpha = 0.16f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .drawBackdrop(
                                backdrop = backdrop,
                                shape = { CircleShape },
                                effects = {
                                    vibrancy()
                                    blur(6.dp.toPx())
                                    lens(12.dp.toPx(), 20.dp.toPx())
                                },
                                onDrawSurface = {
                                    drawRect(Color.White.copy(alpha = 0.55f))
                                }
                            )
                            .border(1.5.dp, Color.White.copy(alpha = 0.85f), CircleShape)
                            .padding(4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.logo_mascot),
                            contentDescription = "困困搬运助手 Logo",
                            modifier = Modifier
                                .size(62.dp)
                                .clip(CircleShape),
                            contentScale = ContentScale.Crop
                        )
                    }

                    Spacer(Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "困困搬运助手",
                                color = Ink,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )

                            val allHidden = accountHidden && passwordHidden
                            GlassPillButton(
                                backdrop = backdrop,
                                text = if (allHidden) "🙈 已隐藏" else "👁 隐藏隐私",
                                textColor = if (allHidden) Accent else StopInk,
                                surfaceColor = if (allHidden) {
                                    Color(0xFF6E8EFF).copy(alpha = 0.38f)
                                } else {
                                    Color(0xFFFF7AA8).copy(alpha = 0.38f)
                                },
                                onClick = {
                                    val hideNow = !allHidden
                                    accountHidden = hideNow
                                    passwordHidden = hideNow
                                    prefs.edit().putBoolean("hide_account", accountHidden).apply()
                                }
                            )
                        }

                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "软天空站内查重 · 可截图 · Liquid Glass",
                            color = Muted,
                            fontSize = 11.5.sp
                        )
                        Spacer(Modifier.height(7.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFFFFD56B).copy(alpha = 0.24f))
                                .border(1.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 10.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = "✦ 实时查重 · 发完自动删 · 关键词过滤",
                                color = BadgeInk,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            // ---------- 2. 实时状态玻璃仪表盘 ----------
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatGlassTile(
                    backdrop = backdrop,
                    label = "今日已发",
                    value = "$todayPublished / ${maxPublish.toIntOrNull()?.coerceAtLeast(1) ?: Cfg.MAX_PUBLISH_PER_DAY}",
                    modifier = Modifier.weight(1f)
                )
                StatGlassTile(
                    backdrop = backdrop,
                    label = "待重查/失败",
                    value = "$failedCount 条",
                    modifier = Modifier.weight(1f)
                )
                StatGlassTile(
                    backdrop = backdrop,
                    label = "本地缓存",
                    value = cacheMb,
                    modifier = Modifier.weight(1f)
                )
            }

            // ---------- 3. 液态玻璃表单卡片 ----------
            GlassCard(
                backdrop = backdrop,
                cornerRadius = 24.dp,
                surfaceColor = Color.White.copy(alpha = 0.14f)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(15.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FieldLabel("账号（手机号）")
                    GlassInputRow(
                        value = account,
                        onValueChange = { account = it },
                        placeholder = "请输入手机号",
                        hidden = accountHidden,
                        keyboardType = KeyboardType.Phone,
                        trailingToggle = {
                            GlassPillButton(
                                backdrop = backdrop,
                                text = if (accountHidden) "显示" else "隐藏",
                                textColor = Accent,
                                surfaceColor = Color.White.copy(alpha = 0.22f),
                                onClick = {
                                    accountHidden = !accountHidden
                                    prefs.edit().putBoolean("hide_account", accountHidden).apply()
                                }
                            )
                        }
                    )

                    FieldLabel("密码（仅内存加密，不落盘）")
                    GlassInputRow(
                        value = password,
                        onValueChange = { password = it },
                        placeholder = "请输入密码",
                        hidden = passwordHidden,
                        keyboardType = KeyboardType.Password,
                        trailingToggle = {
                            GlassPillButton(
                                backdrop = backdrop,
                                text = if (passwordHidden) "显示" else "隐藏",
                                textColor = Accent,
                                surfaceColor = Color.White.copy(alpha = 0.22f),
                                onClick = { passwordHidden = !passwordHidden }
                            )
                        }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            FieldLabel("关注页数")
                            GlassInputRow(
                                value = pages,
                                onValueChange = { pages = it.filter { ch -> ch.isDigit() } },
                                placeholder = "1",
                                hidden = false,
                                keyboardType = KeyboardType.Number
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            FieldLabel("每日发布上限")
                            GlassInputRow(
                                value = maxPublish,
                                onValueChange = { maxPublish = it.filter { ch -> ch.isDigit() } },
                                placeholder = "10",
                                hidden = false,
                                keyboardType = KeyboardType.Number
                            )
                        }
                        Column(modifier = Modifier.weight(1.3f)) {
                            FieldLabel("代理（可空）")
                            GlassInputRow(
                                value = proxy,
                                onValueChange = { proxy = it },
                                placeholder = "host:port",
                                hidden = false,
                                keyboardType = KeyboardType.Uri
                            )
                        }
                    }

                    FieldLabel("跳过关键词（可选，逗号分隔，命中不下载不发）")
                    GlassInputRow(
                        value = skipKeywords,
                        onValueChange = { skipKeywords = it },
                        placeholder = "例如：测试,广告,过期",
                        hidden = false,
                        keyboardType = KeyboardType.Text
                    )

                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                            .border(1.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(16.dp))
                            .clickable { autoPublish = !autoPublish }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = autoPublish,
                            onCheckedChange = { autoPublish = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = Accent,
                                uncheckedColor = Muted
                            )
                        )
                        Text(
                            text = "下载后自动发布（发完自动删除本地文件）",
                            color = Ink,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            // ---------- 4. 主操作胶囊按钮 ----------
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1.35f)
                        .height(50.dp)
                        .drawBackdrop(
                            backdrop = backdrop,
                            shape = { RoundedCornerShape(26.dp) },
                            effects = {
                                vibrancy()
                                blur(8.dp.toPx())
                                lens(16.dp.toPx(), 28.dp.toPx(), true)
                            },
                            onDrawSurface = {
                                drawRect(
                                    Brush.linearGradient(
                                        listOf(
                                            Color(0xFF6682E0).copy(alpha = 0.78f),
                                            Color(0xFF8A9AF0).copy(alpha = 0.72f)
                                        )
                                    )
                                )
                            }
                        )
                        .border(1.2.dp, Color.White.copy(alpha = 0.82f), RoundedCornerShape(26.dp))
                        .clickable {
                            val acc = account.trim()
                            if (acc.isEmpty() || password.isEmpty()) {
                                statusText = "先填账号和密码哦~"
                                return@clickable
                            }
                            val p = pages.toIntOrNull()?.coerceAtLeast(1) ?: 1
                            val cap = maxPublish.toIntOrNull()?.coerceAtLeast(1) ?: Cfg.MAX_PUBLISH_PER_DAY
                            val px = proxy.trim()
                            val kw = skipKeywords.trim()
                            prefs.edit()
                                .putString("account", acc)
                                .putString("pages", p.toString())
                                .putString("max_publish", cap.toString())
                                .putString("skip_keywords", kw)
                                .putString("proxy", px)
                                .putBoolean("publish", autoPublish)
                                .putBoolean("hide_account", accountHidden)
                                .apply()
                            statusText = if (autoPublish) "站内查重并发布中…" else "站内查重下载中…"
                            val intent = Intent(context, CrawlerService::class.java).apply {
                                action = CrawlerService.ACTION_START
                                putExtra("account", acc)
                                putExtra("password", password)
                                putExtra("pages", p)
                                putExtra("maxPublish", cap)
                                putExtra("skipKeywords", kw)
                                putExtra("proxy", px)
                                putExtra("publish", autoPublish)
                                putExtra("dryRun", !autoPublish)
                            }
                            context.startForegroundService(intent)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "开始搬运",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .drawBackdrop(
                            backdrop = backdrop,
                            shape = { RoundedCornerShape(26.dp) },
                            effects = {
                                vibrancy()
                                blur(8.dp.toPx())
                                lens(16.dp.toPx(), 28.dp.toPx(), true)
                            },
                            onDrawSurface = {
                                drawRect(
                                    Brush.linearGradient(
                                        listOf(
                                            Color(0xFFFFE0EC).copy(alpha = 0.72f),
                                            Color(0xFFF8CEE2).copy(alpha = 0.64f)
                                        )
                                    )
                                )
                            }
                        )
                        .border(1.2.dp, Color.White.copy(alpha = 0.88f), RoundedCornerShape(26.dp))
                        .clickable {
                            statusText = "已发送停止信号，正在收尾…"
                            val intent = Intent(context, CrawlerService::class.java).apply {
                                action = CrawlerService.ACTION_STOP
                            }
                            context.startService(intent)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "先停一下",
                        color = StopInk,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // ---------- 5. 快捷工具玻璃条 ----------
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassPillButton(
                    backdrop = backdrop,
                    text = "🧹 清理缓存",
                    textColor = Ink,
                    surfaceColor = Color.White.copy(alpha = 0.18f),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val removed = deleteDirChildren(File(context.filesDir, "media"))
                        try {
                            val db = Db(context)
                            db.clearAllCachedMediaRecords()
                            db.close()
                        } catch (_: Exception) {}
                        refreshStats()
                        Logger.log("手动清理缓存完成（移除 $removed 项）")
                        statusText = "缓存已清空"
                    }
                )
                GlassPillButton(
                    backdrop = backdrop,
                    text = "🔄 重查重复/失败",
                    textColor = Ink,
                    surfaceColor = Color.White.copy(alpha = 0.18f),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        var reset = 0
                        try {
                            val db = Db(context)
                            reset = db.resetDuplicateAndFailed()
                            db.close()
                        } catch (_: Exception) {}
                        refreshStats()
                        Logger.log("已重置 $reset 条重复/失败记录，下次将重新与软天空核对")
                        statusText = "已重置 $reset 条"
                    }
                )
                GlassPillButton(
                    backdrop = backdrop,
                    text = "✕ 清日志",
                    textColor = Muted,
                    surfaceColor = Color.White.copy(alpha = 0.15f),
                    onClick = {
                        logs.clear()
                        statusText = "日志已清空"
                    }
                )
            }

            // ---------- 6. 液态玻璃日志卡片 ----------
            GlassCard(
                backdrop = backdrop,
                cornerRadius = 24.dp,
                surfaceColor = Color.White.copy(alpha = 0.15f)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(13.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "运行日志",
                            color = Ink,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.16f))
                                .border(1.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 9.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = statusText,
                                color = Muted,
                                fontSize = 10.5.sp
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 240.dp, max = 320.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.Black.copy(alpha = 0.22f))
                            .border(1.dp, Color.White.copy(alpha = 0.82f), RoundedCornerShape(16.dp))
                            .verticalScroll(logScrollState)
                            .padding(11.dp)
                    ) {
                        SelectionContainer {
                            Text(
                                text = if (logs.isEmpty()) {
                                    "等待任务启动…\n点击「开始搬运」后将先从软天空同步已发布作品。"
                                } else {
                                    logs.joinToString("\n") { sanitize(it) }
                                },
                                color = Ink,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 16.sp
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun StatGlassTile(
    backdrop: Backdrop,
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = modifier
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(4.dp.toPx())
                    lens(14.dp.toPx(), 26.dp.toPx(), true)
                },
                onDrawSurface = {
                    drawRect(Color.White.copy(alpha = 0.16f))
                }
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.65f), Color.White.copy(alpha = 0.18f))
                ),
                shape = shape
            )
            .padding(horizontal = 10.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            color = Ink,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            color = Muted,
            fontSize = 10.5.sp
        )
    }
}

@Composable
private fun GlassCard(
    backdrop: Backdrop,
    cornerRadius: Dp,
    surfaceColor: Color,
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(5.dp.toPx())
                    lens(22.dp.toPx(), 42.dp.toPx(), true)
                },
                onDrawSurface = {
                    drawRect(surfaceColor)
                }
            )
            .border(
                width = 1.2.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.72f),
                        Color.White.copy(alpha = 0.18f),
                        Color.White.copy(alpha = 0.42f)
                    )
                ),
                shape = shape
            )
    ) {
        content()
    }
}

@Composable
private fun GlassPillButton(
    backdrop: Backdrop,
    text: String,
    textColor: Color,
    surfaceColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(4.dp.toPx())
                    lens(8.dp.toPx(), 16.dp.toPx())
                },
                onDrawSurface = {
                    drawRect(surfaceColor)
                }
            )
            .border(1.dp, Color.White.copy(alpha = 0.85f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun FieldLabel(text: String) {
    Text(
        text = text,
        color = Ink,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 3.dp, top = 2.dp)
    )
}

@Composable
private fun GlassInputRow(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    hidden: Boolean,
    keyboardType: KeyboardType,
    trailingToggle: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.14f))
            .border(1.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = Color(0xFFB7C0EA),
                    fontSize = 13.5.sp
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = Ink, fontSize = 13.5.sp),
                cursorBrush = SolidColor(Accent),
                visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (trailingToggle != null) {
            Spacer(Modifier.width(6.dp))
            trailingToggle()
        }
    }
}

@Composable
private fun LiquidMeshBackground(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val maxSide = maxOf(w, h)

        // 高对比度极光深蓝紫底色，让液态玻璃边缘透镜折射与色彩溢出非常明显
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    Color(0xFF1F2A56),
                    Color(0xFF3A286E),
                    Color(0xFF1D3962)
                ),
                start = Offset.Zero,
                end = Offset(w, h)
            )
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFF4CA8FF).copy(alpha = 0.85f), Color.Transparent),
                center = Offset(w * 0.15f, h * 0.10f),
                radius = maxSide * 0.52f
            ),
            radius = maxSide * 0.52f,
            center = Offset(w * 0.15f, h * 0.10f)
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFFA26BFF).copy(alpha = 0.82f), Color.Transparent),
                center = Offset(w * 0.88f, h * 0.24f),
                radius = maxSide * 0.48f
            ),
            radius = maxSide * 0.48f,
            center = Offset(w * 0.88f, h * 0.24f)
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFFFF78B4).copy(alpha = 0.72f), Color.Transparent),
                center = Offset(w * 0.18f, h * 0.68f),
                radius = maxSide * 0.50f
            ),
            radius = maxSide * 0.50f,
            center = Offset(w * 0.18f, h * 0.68f)
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFF4BE2F2).copy(alpha = 0.68f), Color.Transparent),
                center = Offset(w * 0.84f, h * 0.86f),
                radius = maxSide * 0.46f
            ),
            radius = maxSide * 0.46f,
            center = Offset(w * 0.84f, h * 0.86f)
        )
    }
}
