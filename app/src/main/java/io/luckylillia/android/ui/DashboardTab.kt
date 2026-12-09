package io.luckylillia.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.luckylillia.android.BuildConfig
import io.luckylillia.android.data.AppSettings
import io.luckylillia.android.data.BotSettings
import io.luckylillia.android.runtime.BotStatus
import io.luckylillia.android.runtime.RuntimeSnapshot
import io.luckylillia.android.service.BotForegroundService
import kotlinx.coroutines.delay
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

@Composable
fun DashboardTab(
    runtime: RuntimeSnapshot,
    settings: BotSettings,
    appSettings: AppSettings,
    batteryExempt: Boolean,
    notificationGranted: Boolean,
    onRequestBatteryExemption: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    var portInput by remember(settings.webuiPort) { mutableStateOf(settings.webuiPort.toString()) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(runtime.startedAtMillis, runtime.isActive) {
        while (runtime.isActive && runtime.startedAtMillis != null) {
            nowMillis = System.currentTimeMillis()
            delay(1000)
        }
    }

    val lanIp = remember(settings.allowLan, runtime.status) { findLocalLanIpv4() }
    val statusColor = when (runtime.status) {
        BotStatus.RUNNING -> Color(0xFF16A34A)
        BotStatus.EXTRACTING, BotStatus.STARTING -> Color(0xFFD97706)
        BotStatus.ERROR -> MaterialTheme.colorScheme.error
        BotStatus.STOPPING, BotStatus.STOPPED -> MaterialTheme.colorScheme.outline
    }
    val statusLabel = when (runtime.status) {
        BotStatus.RUNNING -> "运行中"
        BotStatus.EXTRACTING -> "准备中"
        BotStatus.STARTING -> "启动中"
        BotStatus.STOPPING -> "停止中"
        BotStatus.STOPPED -> "已停止"
        BotStatus.ERROR -> "异常"
    }

    val uptimeText = if (runtime.isActive && runtime.startedAtMillis != null) {
        formatUptime((nowMillis - runtime.startedAtMillis).coerceAtLeast(0L))
    } else {
        "--:--:--"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Live Status & Controls Card
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(statusColor),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "幸运莉莉娅 · $statusLabel",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = runtime.errorMessage ?: runtime.statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (runtime.status == BotStatus.ERROR) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Spacer(Modifier.width(8.dp))

                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = uptimeText,
                            style = MaterialTheme.typography.labelLarge,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Text(
                            text = runtime.pid?.let { "PID $it" } ?: "未运行",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                // Equal-width, single-line, undistorted action buttons with compact contentPadding
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { BotForegroundService.startBot(context) },
                        enabled = !runtime.isActive && runtime.status != BotStatus.STOPPING,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("启动", maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
                    }

                    FilledTonalButton(
                        onClick = { BotForegroundService.restartBot(context) },
                        enabled = runtime.isActive,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("重启", maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
                    }

                    OutlinedButton(
                        onClick = { BotForegroundService.stopBot(context) },
                        enabled = runtime.isActive,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("停止", maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
                    }
                }

                HorizontalDivider()

                // Local & LAN WebUI Address Actions
                val localUrl = runtime.localWebUiUrl
                UrlActionRow(
                    label = "本机 WebUI 地址",
                    url = localUrl,
                    onCopy = {
                        copyToClipboard(context, "WebUI 地址", localUrl)
                        onShowMessage("已复制 $localUrl")
                    },
                    onOpen = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(localUrl)))
                        }.onFailure {
                            onShowMessage("无法打开浏览器: ${it.message}")
                        }
                    },
                )

                if (settings.allowLan && lanIp != null) {
                    val lanUrl = "http://$lanIp:${runtime.port}/"
                    UrlActionRow(
                        label = "局域网访问地址",
                        url = lanUrl,
                        onCopy = {
                            copyToClipboard(context, "局域网 WebUI 地址", lanUrl)
                            onShowMessage("已复制 $lanUrl")
                        },
                        onOpen = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(lanUrl)))
                            }
                        },
                    )
                }
            }
        }

        // 2. Network & Port Settings Card
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "网络与 WebUI 设置",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = portInput,
                        onValueChange = { text ->
                            if (text.length <= 5 && text.all { it.isDigit() }) {
                                portInput = text
                            }
                        },
                        label = { Text("WebUI 端口") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )

                    FilledTonalButton(
                        onClick = {
                            val parsed = portInput.toIntOrNull()
                            if (parsed == null || parsed !in 1..65535) {
                                onShowMessage("端口必须是 1 ~ 65535 之间的整数")
                            } else {
                                appSettings.setWebuiPort(parsed)
                                val suffix = if (runtime.isActive) "，重启 LLBot 后生效" else ""
                                onShowMessage("已保存端口 $parsed$suffix")
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
                        modifier = Modifier.height(48.dp),
                    ) {
                        Text("保存", maxLines = 1, softWrap = false)
                    }
                }

                SettingSwitchRow(
                    title = "允许局域网访问",
                    subtitle = if (settings.allowLan) {
                        "监听 0.0.0.0（同局域网设备可访问 WebUI）"
                    } else {
                        "仅监听 127.0.0.1（仅本机可访问）"
                    },
                    checked = settings.allowLan,
                    onCheckedChange = { enabled ->
                        appSettings.setAllowLan(enabled)
                        if (runtime.isActive) {
                            onShowMessage("已更新监听模式，重启 LLBot 后生效")
                        }
                    },
                )
            }
        }

        // 3. Startup & Keep-Alive Settings Card
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "启动与后台保活",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )

                SettingSwitchRow(
                    title = "打开应用时自动启动",
                    subtitle = "冷启动应用时自动拉起后台服务",
                    checked = settings.autoStartOnLaunch,
                    onCheckedChange = { appSettings.setAutoStartOnLaunch(it) },
                )

                SettingSwitchRow(
                    title = "开机自动启动",
                    subtitle = "设备重启完成后尝试自动启动 LLBot 前台服务",
                    checked = settings.autoStartOnBoot,
                    onCheckedChange = { appSettings.setAutoStartOnBoot(it) },
                )

                SettingSwitchRow(
                    title = "后台防休眠 (WakeLock + Wi-Fi 锁)",
                    subtitle = "运行时持有唤醒锁，减少锁屏断连与心跳超时",
                    checked = settings.keepAliveWakeLock,
                    onCheckedChange = { appSettings.setKeepAliveWakeLock(it) },
                )

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.BatteryChargingFull,
                            contentDescription = null,
                            tint = if (batteryExempt) Color(0xFF16A34A) else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("电池优化白名单", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                text = if (batteryExempt) "已忽略电池优化" else "建议开启以防止后台被系统查杀",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    OutlinedButton(
                        onClick = onRequestBatteryExemption,
                        enabled = !batteryExempt,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(40.dp),
                    ) {
                        Text(if (batteryExempt) "已开启" else "去设置", maxLines = 1, softWrap = false)
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Rounded.NotificationsActive,
                                contentDescription = null,
                                tint = if (notificationGranted) Color(0xFF16A34A) else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("常驻通知权限", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(
                                    text = if (notificationGranted) "已授权显示前台服务状态栏通知" else "授权后可在通知栏查看状态并快捷重启/停止",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        OutlinedButton(
                            onClick = onRequestNotificationPermission,
                            enabled = !notificationGranted,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            modifier = Modifier.height(40.dp),
                        ) {
                            Text(if (notificationGranted) "已授权" else "去授权", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }

        // 4. Runtime & Bundle Info Card
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "版本与运行环境",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )

                val bundle = runtime.bundle
                InfoRow("Android 应用", "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                InfoRow("LLBot 核心", bundle?.let { "v${it.botVersion}" } ?: "未同步")
                InfoRow("Node.js 运行时", bundle?.let { "v${it.nodeVersion} (ARM64)" } ?: "未同步")
                InfoRow("系统架构", Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a")
                InfoRow("数据目录", File(context.filesDir, "data").absolutePath)
            }
        }

        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun UrlActionRow(
    label: String,
    url: String,
    onCopy: () -> Unit,
    onOpen: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = url,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row {
            IconButton(onClick = onCopy) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = "复制")
            }
            IconButton(onClick = onOpen) {
                Icon(Icons.Rounded.OpenInBrowser, contentDescription = "浏览器打开")
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(end = 12.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun formatUptime(elapsedMs: Long): String {
    val totalSec = elapsedMs / 1000L
    val hours = totalSec / 3600L
    val minutes = (totalSec % 3600L) / 60L
    val seconds = totalSec % 60L
    return String.format("%02d:%02d:%02d", hours, minutes, seconds)
}

private fun copyToClipboard(context: android.content.Context, label: String, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun findLocalLanIpv4(): String? = runCatching {
    val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
    while (interfaces.hasMoreElements()) {
        val ni = interfaces.nextElement()
        if (!ni.isUp || ni.isLoopback) continue
        val addrs = ni.inetAddresses
        while (addrs.hasMoreElements()) {
            val addr = addrs.nextElement()
            if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                return@runCatching addr.hostAddress
            }
        }
    }
    null
}.getOrNull()
