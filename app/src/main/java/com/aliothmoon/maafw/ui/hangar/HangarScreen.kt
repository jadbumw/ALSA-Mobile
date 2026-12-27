package com.aliothmoon.maafw.ui.hangar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.OndemandVideo
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aliothmoon.maafw.R
import com.aliothmoon.maafw.constant.DefaultDisplayConfig
import com.aliothmoon.maafw.log.HangarHarvest
import com.aliothmoon.maafw.log.HangarHarvestTracker
import com.aliothmoon.maafw.proot.AlasRunController
import com.aliothmoon.maafw.proot.AlasRunState
import com.aliothmoon.maafw.service.HostState
import com.aliothmoon.maafw.theme.MaaDesignTokens
import com.aliothmoon.maafw.ui.components.MaaButton
import com.aliothmoon.maafw.ui.components.MaaCard
import com.aliothmoon.maafw.ui.components.alasCurrentTaskText
import com.aliothmoon.maafw.ui.components.maaClickable
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.util.Locale

/**
 * 挂机 tab：虚拟屏实时画面 + 当前任务 / 当前资源（本次启动变动）+ 开启/停止挂机
 *
 * 画面走 native bridge_preview 通道（AIDL setMonitorSurface，零拷贝）；
 * 预览面本体是 AppRoot 持有的 movableContent（见 HangarPreview.kt），点卡片进全屏时搬走，
 * 页面不可见即摘面，不给看不到的画面白烧帧。
 * 配置与工具入口在 ALAS WebUI，本页只承担日常挂机的「看状态 + 启停」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HangarScreen(
    active: Boolean,
    previewContent: (@Composable () -> Unit)?,
    onEnterFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
    hostState: HostState = koinInject(),
    alasController: AlasRunController = koinInject(),
    harvestTracker: HangarHarvestTracker = koinInject(),
) {
    val snapshot by hostState.snapshot.collectAsStateWithLifecycle()
    val alas by alasController.state.collectAsStateWithLifecycle()
    val harvest by harvestTracker.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    // 本页可见且特权连接就绪时自动补一次「开始」链路建虚拟屏（HostState 内幂等）
    LaunchedEffect(active, snapshot.privilegedConnected) {
        if (active && snapshot.privilegedConnected) {
            hostState.ensureEnvironmentStarted()
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.nav_hangar),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            // AppRoot 的 Scaffold 已吃掉状态栏顶部 inset，这里不能再加一次
            windowInsets = WindowInsets(0, 0, 0, 0),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
                titleContentColor = MaterialTheme.colorScheme.onBackground,
            ),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(
                    start = MaaDesignTokens.Spacing.lg,
                    end = MaaDesignTokens.Spacing.lg,
                    bottom = MaaDesignTokens.Spacing.md,
                ),
            verticalArrangement = Arrangement.spacedBy(MaaDesignTokens.Spacing.md),
        ) {
            VdPreview(
                // 判据只看虚拟屏存在性：桥 ping 抖动不拆预览（预览不走桥 TCP，
                // 桥挂了画面照渲染）；屏真没了（特权断线快照清零）才给「启动环境」
                envUp = snapshot.vdDisplayId != DefaultDisplayConfig.DISPLAY_NONE,
                onStartEnv = { scope.launch { hostState.ensureEnvironmentStarted() } },
                content = previewContent,
                onEnterFullscreen = onEnterFullscreen,
                modifier = Modifier.fillMaxWidth(),
            )
            HangarInfoCard(
                alas = alas,
                harvest = harvest,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.weight(1f))
            MaaButton(
                onClick = {
                    when {
                        alas.runnerAlive -> alasController.stopAlas()
                        alas.paused -> alasController.resumeAlas()
                        else -> alasController.startAlas()
                    }
                },
                enabled = alas.reachable && !alas.busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
            ) {
                Text(
                    text = stringResource(
                        when {
                            alas.runnerAlive -> R.string.hangar_stop_alas
                            alas.paused -> R.string.hangar_resume_alas
                            else -> R.string.hangar_start_alas
                        }
                    ),
                )
            }
        }
    }
}

/** 当前任务 + 当前资源：只读卡片，不堆诊断行与日志板 */
@Composable
private fun HangarInfoCard(
    alas: AlasRunState,
    harvest: HangarHarvest,
    modifier: Modifier = Modifier,
) {
    val oilLabel = stringResource(R.string.hangar_resource_oil)
    val coinLabel = stringResource(R.string.hangar_resource_coin)
    val diamondLabel = stringResource(R.string.hangar_resource_diamond)
    val neutralColor = MaterialTheme.colorScheme.onSurfaceVariant
    val resourceValue = buildAnnotatedString {
        // 三项资源各占一行，避免手机窄列把「物资」「钻石」从中间折行
        appendResourceEntry(oilLabel, harvest.oil, harvest.oilDelta, signedDelta = true, neutralColor)
        append('\n')
        appendResourceEntry(coinLabel, harvest.coin, harvest.coinDelta, signedDelta = false, neutralColor)
        append('\n')
        appendResourceEntry(diamondLabel, harvest.diamond, harvest.diamondDelta, signedDelta = false, neutralColor)
    }
    MaaCard(
        modifier = modifier,
        contentPadding = PaddingValues(
            horizontal = MaaDesignTokens.Card.innerPadding,
            vertical = MaaDesignTokens.Spacing.md,
        ),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MaaDesignTokens.Spacing.md)) {
            HangarInfoRow(
                label = stringResource(R.string.overlay_current_task),
                value = AnnotatedString(alasCurrentTaskText(alas)),
                supporting = if (alas.runnerAlive && alas.selectedConfig.isNotBlank() &&
                    alas.runningConfig != null && alas.runningConfig != alas.selectedConfig
                ) {
                    stringResource(R.string.hangar_current_config, alas.runningConfig)
                } else {
                    null
                },
            )
            HangarInfoRow(
                label = stringResource(R.string.hangar_harvest_title),
                value = resourceValue,
                supporting = stringResource(
                    R.string.hangar_harvest_summary,
                    harvest.battles,
                    harvest.tasks,
                ),
            )
        }
    }
}

private const val RESOURCE_GAP = "\u00A0"
private val ResourceGainColor = Color(0xFF16A34A)
private val ResourceLossColor = Color(0xFFDC2626)

private fun AnnotatedString.Builder.appendResourceEntry(
    label: String,
    current: Long?,
    delta: Long,
    signedDelta: Boolean,
    neutralColor: Color,
) {
    append(label)
    append(RESOURCE_GAP)
    if (current == null) {
        append("--")
        return
    }
    append(formatResourceAmount(current))
    append(RESOURCE_GAP)
    val deltaText: String
    val deltaColor: Color
    if (signedDelta) {
        when {
            delta > 0 -> {
                deltaText = "(+${formatResourceAmount(delta)})"
                deltaColor = ResourceGainColor
            }
            delta < 0 -> {
                deltaText = "(-${formatResourceAmount(-delta)})"
                deltaColor = ResourceLossColor
            }
            else -> {
                deltaText = "(0)"
                deltaColor = neutralColor
            }
        }
    } else {
        deltaText = "(+${formatResourceAmount(delta)})"
        deltaColor = ResourceGainColor
    }
    withStyle(SpanStyle(color = deltaColor)) { append(deltaText) }
}

private fun formatResourceAmount(value: Long): String = String.format(Locale.US, "%,d", value)

@Composable
private fun HangarInfoRow(
    label: String,
    value: AnnotatedString,
    supporting: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(MaaDesignTokens.Spacing.sm),
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(0.36f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(
            modifier = Modifier.weight(0.64f),
            horizontalAlignment = Alignment.End,
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.End,
            )
            if (!supporting.isNullOrEmpty()) {
                Text(
                    text = supporting,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}

/**
 * 虚拟屏画面卡：环境在跑显示实时预览，没跑给占位 + 一键拉起
 *
 * [envUp] 的判据是虚拟屏存在性（vdDisplayId），不含桥 ping——分支一切换
 * content 就离开 composition、SurfaceView 整体销毁重建，桥探测抖动会把
 * 亚秒级的重挂放大成秒级黑屏 + 「启动环境」闪现
 *
 * 内嵌画面只响应「单击进全屏」，不转发触摸（防误触）；
 * [content] 为 null 表示画面已搬去全屏宿主，显示占位
 */
@Composable
private fun VdPreview(
    envUp: Boolean,
    onStartEnv: () -> Unit,
    content: (@Composable () -> Unit)?,
    onEnterFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .aspectRatio(DefaultDisplayConfig.WIDTH.toFloat() / DefaultDisplayConfig.HEIGHT)
            .clip(MaterialTheme.shapes.medium)
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        when {
            envUp && content != null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .maaClickable(onClick = onEnterFullscreen),
                ) {
                    content()
                }
            }

            envUp -> PreviewPlaceholder(
                textRes = R.string.hangar_preview_moved,
            )

            else -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MaaDesignTokens.Spacing.sm),
                ) {
                    PreviewPlaceholder(textRes = R.string.hangar_env_down)
                    MaaButton(onClick = onStartEnv) {
                        Text(stringResource(R.string.hangar_env_start))
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewPlaceholder(textRes: Int) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MaaDesignTokens.Spacing.sm),
    ) {
        Icon(
            imageVector = Icons.Outlined.OndemandVideo,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
                .copy(alpha = MaaDesignTokens.Alpha.disabledContent),
            modifier = Modifier.size(MaaDesignTokens.IconSize.lg),
        )
        Text(
            text = stringResource(textRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
                .copy(alpha = MaaDesignTokens.Alpha.disabledContent),
        )
    }
}