package io.luckylillia.android.ui

import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.luckylillia.android.LuckyLilliaApp
import io.luckylillia.android.runtime.BotStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class MainTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
) {
    WEBUI("webui", "主页", Icons.Rounded.Home),
    DASHBOARD("dashboard", "控制台", Icons.Rounded.Tune),
    LOGS("logs", "日志", Icons.Rounded.Terminal),
    ;

    companion object {
        fun fromRoute(value: String): MainTab? = when {
            value.equals("home", ignoreCase = true) -> WEBUI
            else -> entries.firstOrNull { it.route.equals(value, ignoreCase = true) }
        }
    }
}

@Composable
fun MainScreen(
    app: LuckyLilliaApp,
    selectedTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
    isMenuExpanded: Boolean,
    onSetMenuExpanded: (Boolean) -> Unit,
    batteryExempt: Boolean,
    notificationGranted: Boolean,
    onRequestBatteryExemption: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onShowFileChooser: (ValueCallback<Array<Uri>>, WebChromeClient.FileChooserParams?) -> Boolean,
) {
    val runtime by app.processManager.state.collectAsStateWithLifecycle()
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val logs by app.logBuffer.lines.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val showMessage: (String) -> Unit = { message ->
        coroutineScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    val statusDotColor = when (runtime.status) {
        BotStatus.RUNNING -> Color(0xFF22C55E)
        BotStatus.STARTING, BotStatus.EXTRACTING -> Color(0xFFF59E0B)
        BotStatus.ERROR -> MaterialTheme.colorScheme.error
        BotStatus.STOPPED, BotStatus.STOPPING -> MaterialTheme.colorScheme.outline
    }

    // Back from Dashboard or Logs returns cleanly to Home when menu is collapsed.
    BackHandler(enabled = !isMenuExpanded && selectedTab != MainTab.WEBUI) {
        onSelectTab(MainTab.WEBUI)
    }

    // Back collapses the floating capsule dock first whenever it is open.
    BackHandler(enabled = isMenuExpanded) {
        onSetMenuExpanded(false)
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // 1. Full-viewport active content (zero docked bottom bar stealing vertical space)
            if (selectedTab == MainTab.WEBUI || runtime.status == BotStatus.RUNNING) {
                WebUiTab(
                    runtime = runtime,
                    isTabVisible = selectedTab == MainTab.WEBUI,
                    isMenuExpanded = isMenuExpanded,
                    onShowFileChooser = onShowFileChooser,
                )
            }

            if (selectedTab == MainTab.DASHBOARD) {
                DashboardTab(
                    runtime = runtime,
                    settings = settings,
                    appSettings = app.settings,
                    batteryExempt = batteryExempt,
                    notificationGranted = notificationGranted,
                    onRequestBatteryExemption = onRequestBatteryExemption,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onShowMessage = showMessage,
                )
            }

            if (selectedTab == MainTab.LOGS) {
                LogsTab(
                    logs = logs,
                    logBuffer = app.logBuffer,
                    onShowMessage = showMessage,
                )
            }

            // 2. Click-outside subtle scrim to dismiss expanded floating dock
            AnimatedVisibility(
                visible = isMenuExpanded,
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(150)),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.16f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSetMenuExpanded(false) },
                        ),
                )
            }

            // 3. Default-collapsed draggable edge-snapping floating handle
            val density = LocalDensity.current
            val handleSizeDp = 44.dp
            val edgeMarginDp = 8.dp
            val verticalMarginDp = 12.dp

            val containerW = with(density) { maxWidth.toPx() }
            val containerH = with(density) { maxHeight.toPx() }
            val handlePx = with(density) { handleSizeDp.toPx() }
            val edgeMarginPx = with(density) { edgeMarginDp.toPx() }
            val verticalMarginPx = with(density) { verticalMarginDp.toPx() }

            val minX = edgeMarginPx
            val maxX = (containerW - handlePx - edgeMarginPx).coerceAtLeast(minX)
            val minY = verticalMarginPx
            val maxY = (containerH - handlePx - verticalMarginPx).coerceAtLeast(minY)

            val targetRestingX = if (settings.floatingHandleOnRight) maxX else minX
            val targetRestingY = (minY + (maxY - minY) * settings.floatingHandleVerticalFraction)
                .coerceIn(minY, maxY)

            val offsetX = remember { Animatable(targetRestingX) }
            var offsetY by remember { mutableFloatStateOf(targetRestingY) }
            var isDragging by remember { mutableStateOf(false) }
            var isIdle by remember { mutableStateOf(false) }
            var interactionTick by remember { mutableIntStateOf(0) }

            // Re-align resting coordinates cleanly when viewport size or persisted preference changes
            LaunchedEffect(containerW, containerH, settings.floatingHandleOnRight, settings.floatingHandleVerticalFraction) {
                if (!isDragging) {
                    offsetX.snapTo(targetRestingX)
                    offsetY = targetRestingY
                }
            }

            // Gently dim handle after 3s of idle so it barely intrudes on WebUI
            LaunchedEffect(interactionTick, isDragging, isMenuExpanded) {
                if (isDragging || isMenuExpanded) {
                    isIdle = false
                } else {
                    isIdle = false
                    delay(3000)
                    isIdle = true
                }
            }

            val handleAlpha by animateFloatAsState(
                targetValue = if (isIdle && !isDragging) 0.58f else 1f,
                animationSpec = tween(350),
                label = "FloatingHandleAlpha",
            )

            Box(
                modifier = Modifier
                    .offset { IntOffset(offsetX.value.roundToInt(), offsetY.roundToInt()) }
                    .size(handleSizeDp)
                    .pointerInput(containerW, containerH, isMenuExpanded) {
                        if (isMenuExpanded) return@pointerInput
                        detectDragGestures(
                            onDragStart = {
                                isDragging = true
                                isIdle = false
                                interactionTick++
                            },
                            onDragCancel = {
                                isDragging = false
                                interactionTick++
                                coroutineScope.launch {
                                    val snapRight = (offsetX.value + handlePx / 2f) >= containerW / 2f
                                    val destX = if (snapRight) maxX else minX
                                    offsetX.animateTo(
                                        destX,
                                        animationSpec = spring(
                                            dampingRatio = 0.78f,
                                            stiffness = Spring.StiffnessMedium,
                                        ),
                                    )
                                }
                            },
                            onDragEnd = {
                                isDragging = false
                                interactionTick++
                                val snapRight = (offsetX.value + handlePx / 2f) >= containerW / 2f
                                val destX = if (snapRight) maxX else minX
                                val spanY = (maxY - minY).coerceAtLeast(1f)
                                val fraction = ((offsetY - minY) / spanY).coerceIn(0.10f, 0.88f)
                                app.settings.setFloatingHandlePosition(snapRight, fraction)
                                coroutineScope.launch {
                                    offsetX.animateTo(
                                        destX,
                                        animationSpec = spring(
                                            dampingRatio = 0.78f,
                                            stiffness = Spring.StiffnessMedium,
                                        ),
                                    )
                                }
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val nextX = (offsetX.value + dragAmount.x).coerceIn(minX, maxX)
                                offsetY = (offsetY + dragAmount.y).coerceIn(minY, maxY)
                                coroutineScope.launch { offsetX.snapTo(nextX) }
                            },
                        )
                    },
            ) {
                AnimatedVisibility(
                    visible = !isMenuExpanded,
                    enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.85f, animationSpec = tween(180)),
                    exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.85f, animationSpec = tween(140)),
                ) {
                    FloatingMenuHandle(
                        statusDotColor = statusDotColor,
                        alpha = handleAlpha,
                        onClick = {
                            interactionTick++
                            onSetMenuExpanded(true)
                        },
                    )
                }
            }

            // 4. Expanded floating capsule dock near the bottom
            AnimatedVisibility(
                visible = isMenuExpanded,
                enter = slideInVertically(tween(220)) { it / 2 } + fadeIn(tween(180)),
                exit = slideOutVertically(tween(180)) { it / 2 } + fadeOut(tween(140)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                FloatingCapsuleDock(
                    selectedTab = selectedTab,
                    statusDotColor = statusDotColor,
                    showStatusDot = runtime.status != BotStatus.STOPPED,
                    onSelectTab = { tab ->
                        onSelectTab(tab)
                        onSetMenuExpanded(false)
                    },
                    onCollapse = { onSetMenuExpanded(false) },
                )
            }
        }
    }
}

@Composable
private fun FloatingMenuHandle(
    statusDotColor: Color,
    alpha: Float,
    onClick: () -> Unit,
) {
    val bgColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.90f)
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = bgColor,
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f)),
        modifier = Modifier
            .fillMaxSize()
            .alpha(alpha),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Widgets,
                contentDescription = "打开菜单",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 7.dp, end = 7.dp)
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(statusDotColor)
                    .border(1.5.dp, bgColor, CircleShape),
            )
        }
    }
}

@Composable
private fun FloatingCapsuleDock(
    selectedTab: MainTab,
    statusDotColor: Color,
    showStatusDot: Boolean,
    onSelectTab: (MainTab) -> Unit,
    onCollapse: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        tonalElevation = 6.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            MainTab.entries.forEach { tab ->
                val selected = selectedTab == tab
                val containerColor = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    Color.Transparent
                }
                val contentColor = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(containerColor)
                        .clickable(
                            role = Role.Tab,
                            onClick = { onSelectTab(tab) },
                        )
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Box {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = contentColor,
                            modifier = Modifier.size(18.dp),
                        )
                        if (tab == MainTab.WEBUI && showStatusDot) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 2.dp, y = (-2).dp)
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(statusDotColor),
                            )
                        }
                    }
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = contentColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .padding(horizontal = 2.dp)
                    .width(1.dp)
                    .height(22.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            )

            IconButton(
                onClick = onCollapse,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "收起菜单",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
