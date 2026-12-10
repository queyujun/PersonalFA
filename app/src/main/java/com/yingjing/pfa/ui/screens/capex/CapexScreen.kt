package com.yingjing.pfa.ui.screens.capex

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.yingjing.pfa.R
import com.yingjing.pfa.domain.model.CapexMethod
import com.yingjing.pfa.domain.model.CapexMetric
import com.yingjing.pfa.domain.model.CapexMetricCodes
import com.yingjing.pfa.domain.model.CapexSeriesCodes
import com.yingjing.pfa.domain.model.CapexSnapshot
import com.yingjing.pfa.domain.repository.CapexFailure
import com.yingjing.pfa.ui.components.GlassCard
import com.yingjing.pfa.ui.screens.sentiment.Sparkline
import com.yingjing.pfa.ui.theme.LocalMarketTokens
import com.yingjing.pfa.ui.theme.LocalSemanticColors
import com.yingjing.pfa.ui.theme.MarketBackground
import com.yingjing.pfa.ui.theme.MarketTheme
import java.util.Locale

/** AI 资本开支四层观察页。 */
@Composable
fun CapexScreen(
    onBack: () -> Unit,
    onOpenAiSettings: () -> Unit,
    viewModel: CapexViewModel = hiltViewModel(),
) {
    MarketTheme {
        CapexContent(onBack, onOpenAiSettings, viewModel)
    }
}

@Composable
private fun CapexContent(
    onBack: () -> Unit,
    onOpenAiSettings: () -> Unit,
    viewModel: CapexViewModel,
) {
    val state by viewModel.uiState.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var showManual by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }

    LaunchedEffect(state.notice) {
        state.notice?.let {
            snackbar.showSnackbar(capexNoticeText(context, it))
            viewModel.clearNotice()
        }
    }

    // 打开页面：已配置且距上次同步超过 6 小时时自动拉一次。
    LaunchedEffect(state.loaded) {
        if (state.loaded) viewModel.onScreenOpened()
    }

    MarketBackground {
        Column(Modifier.fillMaxSize()) {
            CapexTopBar(
                busy = state.refreshing || state.updatingAi || state.syncing,
                onBack = onBack,
                onRefresh = viewModel::refreshAuto,
                onSync = viewModel::syncNow,
                onSettings = { showSettings = true },
                showLocalRefresh = !state.cloudConfigured,
            )
            if (state.refreshing || state.updatingAi || state.syncing) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (!state.loaded) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CapexAlertBanner(state.snapshot?.payload)
                    CapexHero(
                        state = state,
                        onAiUpdate = viewModel::updateWithAi,
                        onManual = { showManual = true },
                        onUndo = viewModel::undoLatest,
                        onOpenAiSettings = onOpenAiSettings,
                    )
                    if (state.snapshot == null) {
                        Text(
                            stringResource(R.string.capex_empty_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    CommercializationCard(state, onEdit = { showManual = true })
                    FinancingCard(state)
                    TokenCard(state)
                    PowerCard(state, onEdit = { showManual = true })

                    CapexDataTimes(state.snapshot?.payload)

                    Text(
                        stringResource(R.string.capex_source_footer),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, bottom = 26.dp),
                    )
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    if (showManual) {
        CapexManualSheet(
            snapshot = state.snapshot,
            onDismiss = { showManual = false },
            onSave = {
                viewModel.saveManual(it)
                showManual = false
            },
        )
    }
    state.preview?.let { preview ->
        CapexPreviewDialog(
            preview = preview,
            applying = state.updatingAi,
            onApply = viewModel::applyPreview,
            onDismiss = viewModel::discardPreview,
        )
    }
    if (showSettings) {
        CapexSettingsDialog(
            cloudConfigured = state.cloudConfigured,
            previewBeforeApply = state.previewBeforeApply,
            onPreviewChange = viewModel::setPreviewBeforeApply,
            serverUrl = state.syncServerUrl,
            tokenSet = state.syncTokenSet,
            lastSyncAt = state.lastSyncAt,
            onServerUrlChange = viewModel::setServerUrl,
            onTokenChange = viewModel::setSyncToken,
            onSyncNow = viewModel::syncNow,
            onOpenAiSettings = {
                showSettings = false
                onOpenAiSettings()
            },
            onDismiss = { showSettings = false },
        )
    }
}

@Composable
private fun CapexTopBar(
    busy: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSync: () -> Unit,
    onSettings: () -> Unit,
    showLocalRefresh: Boolean,
) {
    Row(
        Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
        }
        Text(
            stringResource(R.string.capex_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onSync, enabled = !busy) {
            Icon(Icons.Filled.CloudDownload, contentDescription = stringResource(R.string.capex_sync_now))
        }
        // 配好云端同步后不再显示本地行情刷新：手机自己抓 FRED 既慢又常超时，
        // 而且会写出一份 AUTO 快照覆盖云端的 REMOTE 结果。
        if (showLocalRefresh) {
            IconButton(onClick = onRefresh, enabled = !busy) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(19.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.capex_refresh_quotes))
                }
            }
        }
        IconButton(onClick = onSettings) {
            Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.capex_open_settings))
        }
    }
}

/**
 * 云端数据告警横幅。
 *
 * 触发条件（任一）：
 * - 快照 status == failed：本次一条新数据都没取到，页面上全是旧值；
 * - 存在 missing / stale 告警。
 *
 * 目的很直接：让「源站改版导致抓取失效」这件事在同步时立刻可见，
 * 而不是让人自己发现某个数字几个月没动。
 */
/**
 * 页脚的数据时间戳：逐项列出每个指标自身的发布日期（`as_of`）。
 *
 * 用户看到的数字有的来自当日行情、有的来自上一季财报，光看页面分不出来。
 * 这里用小字把「这个数是什么时候的」摊开，配合 stale 标记判断可信度。
 */
@Composable
private fun CapexDataTimes(payload: com.yingjing.pfa.domain.model.CapexPayload?) {
    if (payload == null) return
    val rows = (CapexMetricCodes.auto + CapexMetricCodes.manual).mapNotNull { code ->
        payload.metrics[code]?.let { code to it.asOf }
    }
    if (rows.isEmpty()) return
    Spacer(Modifier.height(10.dp))
    Text(
        stringResource(R.string.capex_data_times),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(4.dp))
    rows.forEach { (code, asOf) ->
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                stringResource(capexMetricLabelRes(code)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                asOf,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CapexAlertBanner(payload: com.yingjing.pfa.domain.model.CapexPayload?) {
    if (payload == null) return
    val missing = payload.warnings.count { it.startsWith("missing:") }
    val stale = payload.warnings.count { it.startsWith("stale:") }
    val failed = payload.remoteStatus == "failed"
    if (!failed && missing == 0 && stale == 0) return

    val bg = MaterialTheme.colorScheme.errorContainer
    val fg = MaterialTheme.colorScheme.onErrorContainer
    Column(
        Modifier
            .fillMaxWidth()
            .background(bg, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            stringResource(R.string.capex_alert_title),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = fg,
        )
        if (failed) {
            Spacer(Modifier.height(3.dp))
            Text(
                stringResource(R.string.capex_alert_failed),
                style = MaterialTheme.typography.bodySmall,
                color = fg,
            )
        }
        if (missing + stale > 0) {
            Spacer(Modifier.height(3.dp))
            Text(
                stringResource(R.string.capex_alert_counts, missing, stale),
                style = MaterialTheme.typography.bodySmall,
                color = fg,
            )
        }
    }
}

@Composable
private fun CapexHero(
    state: CapexUiState,
    onAiUpdate: () -> Unit,
    onManual: () -> Unit,
    onUndo: () -> Unit,
    onOpenAiSettings: () -> Unit,
) {
    val market = LocalMarketTokens.current
    val snapshot = state.snapshot
    val payload = snapshot?.payload
    val summary = payload?.layers?.get("financing")?.summary
        ?: payload?.layers?.get("commercialization")?.summary
        ?: if (snapshot != null) {
            stringResource(R.string.capex_auto_summary)
        } else {
            stringResource(R.string.capex_empty_title)
        }
    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.linearGradient(market.heroGradient), RoundedCornerShape(20.dp))
            .padding(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.capex_title),
                color = Color.White.copy(alpha = 0.92f),
                style = MaterialTheme.typography.bodyMedium,
            )
            CapexMethodBadge(snapshot?.method ?: CapexMethod.AUTO)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            summary,
            color = Color.White,
            style = MaterialTheme.typography.titleLarge,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            payload?.asOf?.let { stringResource(R.string.capex_updated_at, it) }.orEmpty(),
            color = Color.White.copy(alpha = 0.72f),
            style = MaterialTheme.typography.labelSmall,
        )
        Spacer(Modifier.height(11.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            HeroTile(
                label = stringResource(R.string.capex_layer_commercialization),
                value = formatCapexMetric(payload?.metrics?.get(CapexMetricCodes.CLOUD_OPERATING_MARGIN)),
                hint = stringResource(R.string.capex_badge_manual),
                modifier = Modifier.weight(1f),
            )
            HeroTile(
                label = stringResource(R.string.capex_metric_dgs10),
                value = formatCapexMetric(payload?.metrics?.get(CapexMetricCodes.DGS10)),
                hint = stringResource(R.string.capex_badge_auto),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(7.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            HeroTile(
                label = stringResource(R.string.capex_layer_token),
                value = formatCapexMetric(payload?.metrics?.get(CapexMetricCodes.TOKEN_MEDIAN)),
                hint = stringResource(R.string.capex_badge_auto),
                modifier = Modifier.weight(1f),
            )
            HeroTile(
                label = stringResource(R.string.capex_layer_power),
                value = formatCapexMetric(payload?.metrics?.get(CapexMetricCodes.EIA_MONTHLY_ADDITIONS)),
                hint = stringResource(R.string.capex_badge_manual),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(11.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            // 云端同步已配置时隐藏本地 AI 更新：判读由服务器算好随快照下发，
            // 本地再算一遍会覆盖云端结果并把徽标打回「AI」。
            if (!state.cloudConfigured) {
                Button(
                    onClick = onAiUpdate,
                    enabled = !(state.refreshing || state.updatingAi),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFF173A56),
                        disabledContainerColor = Color.White.copy(alpha = 0.5f),
                        disabledContentColor = Color(0xFF173A56).copy(alpha = 0.6f),
                    ),
                ) {
                    if (state.updatingAi) {
                        CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(7.dp))
                    }
                    Text(
                        stringResource(if (state.updatingAi) R.string.capex_ai_updating else R.string.capex_ai_update),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            OutlinedButton(
                onClick = onManual,
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.42f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            ) {
                Text(stringResource(R.string.capex_manual_entry))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            // 云端同步已配置时，本页不再调用本地 DeepSeek，AI 档案入口一并收起；
            // 该档案仍可在「设置 → AI 档案」里改（AI 资产报告/持仓分析在用）。
            if (state.cloudConfigured) {
                Spacer(Modifier.weight(1f))
            } else {
                TextButton(onClick = onOpenAiSettings) {
                    Text(
                        stringResource(R.string.capex_ai_settings),
                        color = Color.White.copy(alpha = 0.78f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            if (snapshot != null) {
                TextButton(onClick = onUndo) {
                    Text(
                        stringResource(R.string.capex_undo),
                        color = Color.White.copy(alpha = 0.78f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroTile(label: String, value: String, hint: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .background(Color.White.copy(alpha = 0.11f), RoundedCornerShape(13.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(label, color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall)
        Text(
            value,
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Black,
        )
        Text(hint, color = Color.White.copy(alpha = 0.66f), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun CommercializationCard(state: CapexUiState, onEdit: () -> Unit) {
    val payload = state.snapshot?.payload
    CapexCard(
        title = stringResource(R.string.capex_layer_commercialization),
        badge = CapexMethod.MANUAL,
        onEdit = onEdit,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCell(
                label = stringResource(R.string.capex_manual_cloud_margin),
                metric = payload?.metrics?.get(CapexMetricCodes.CLOUD_OPERATING_MARGIN),
                modifier = Modifier.weight(1f),
            )
            MetricCell(
                label = stringResource(R.string.capex_manual_ex_frontier),
                metric = payload?.metrics?.get(CapexMetricCodes.EX_FRONTIER_ORDER_GROWTH),
                modifier = Modifier.weight(1f),
            )
        }
        LayerSummary(payload, "commercialization")
    }
}

@Composable
private fun FinancingCard(state: CapexUiState) {
    val payload = state.snapshot?.payload
    val market = LocalMarketTokens.current
    CapexCard(
        title = stringResource(R.string.capex_section_rates),
        badge = CapexMethod.AUTO,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCell(
                label = stringResource(R.string.capex_metric_dgs10),
                metric = payload?.metrics?.get(CapexMetricCodes.DGS10),
                modifier = Modifier.weight(1f),
            )
            MetricCell(
                label = stringResource(R.string.capex_metric_baa10y),
                metric = payload?.metrics?.get(CapexMetricCodes.BAA10Y),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCell(
                label = stringResource(R.string.capex_metric_hy_oas),
                metric = payload?.metrics?.get(CapexMetricCodes.HY_OAS),
                modifier = Modifier.weight(1f),
            )
            MetricCell(
                label = stringResource(R.string.capex_metric_ig_oas),
                metric = payload?.metrics?.get(CapexMetricCodes.IG_OAS),
                modifier = Modifier.weight(1f),
            )
        }
        val rates = state.series[CapexSeriesCodes.DGS10].orEmpty().map { it.value }
        if (rates.size >= 2) {
            Spacer(Modifier.height(8.dp))
            Sparkline(
                values = rates,
                color = market.env,
                modifier = Modifier.fillMaxWidth().height(38.dp),
                description = stringResource(R.string.capex_chart_10y),
            )
            Text(
                stringResource(R.string.capex_chart_10y),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                CapexMetricCodes.CRWV,
                CapexMetricCodes.ORCL,
                CapexMetricCodes.HYG,
            ).forEach { code ->
                PriceCell(code, payload?.metrics?.get(code), Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(5.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(CapexMetricCodes.OBDC, CapexMetricCodes.ARCC).forEach { code ->
                PriceCell(code, payload?.metrics?.get(code), Modifier.weight(1f))
            }
            Spacer(Modifier.weight(1f))
        }
        LayerSummary(payload, "financing")
    }
}

@Composable
private fun TokenCard(state: CapexUiState) {
    val payload = state.snapshot?.payload
    CapexCard(
        title = stringResource(R.string.capex_layer_token),
        badge = CapexMethod.AUTO,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCell(
                label = stringResource(R.string.capex_metric_token_median),
                metric = payload?.metrics?.get(CapexMetricCodes.TOKEN_MEDIAN),
                modifier = Modifier.weight(1f),
            )
            MetricCell(
                label = stringResource(R.string.capex_metric_token_models),
                metric = payload?.metrics?.get(CapexMetricCodes.TOKEN_MODELS),
                modifier = Modifier.weight(1f),
            )
        }
        LayerSummary(payload, "token")
    }
}

@Composable
private fun PowerCard(state: CapexUiState, onEdit: () -> Unit) {
    val payload = state.snapshot?.payload
    CapexCard(
        title = stringResource(R.string.capex_layer_power),
        badge = CapexMethod.MANUAL,
        onEdit = onEdit,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCell(
                label = stringResource(R.string.capex_manual_eia),
                metric = payload?.metrics?.get(CapexMetricCodes.EIA_MONTHLY_ADDITIONS),
                modifier = Modifier.weight(1f),
            )
            MetricCell(
                label = stringResource(R.string.capex_manual_pjm),
                metric = payload?.metrics?.get(CapexMetricCodes.PJM_CAPACITY_PRICE),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(6.dp))
        MetricCell(
            label = stringResource(R.string.capex_manual_gev),
            metric = payload?.metrics?.get(CapexMetricCodes.GEV_BACKLOG),
            modifier = Modifier.fillMaxWidth(),
        )
        LayerSummary(payload, "power")
    }
}

@Composable
private fun CapexCard(
    title: String,
    badge: CapexMethod,
    onEdit: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                CapexMethodBadge(badge)
                if (onEdit != null) {
                    TextButton(onClick = onEdit) {
                        Text(stringResource(R.string.capex_manual_entry), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            Spacer(Modifier.height(7.dp))
            content()
        }
    }
}

@Composable
private fun MetricCell(label: String, metric: CapexMetric?, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            formatCapexMetric(metric),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Black,
        )
        when {
            metric == null -> Text(
                stringResource(R.string.capex_badge_pending),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            metric.stale -> Text(
                stringResource(R.string.capex_stale_marker),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun PriceCell(code: String, metric: CapexMetric?, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            stringResource(capexMetricLabelRes(code)),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            formatCapexMetric(metric),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun LayerSummary(payload: com.yingjing.pfa.domain.model.CapexPayload?, layer: String) {
    val note = payload?.layers?.get(layer)
    if (note == null || note.summary.isBlank()) return
    Spacer(Modifier.height(8.dp))
    Text(
        note.summary,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun CapexMethodBadge(method: CapexMethod) {
    val market = LocalMarketTokens.current
    val semantic = LocalSemanticColors.current
    val (text, color) = when (method) {
        CapexMethod.AUTO -> stringResource(R.string.capex_badge_auto) to market.env
        CapexMethod.AI -> stringResource(R.string.capex_badge_ai) to semantic.cat3
        CapexMethod.MANUAL -> stringResource(R.string.capex_badge_manual) to semantic.cat4
        CapexMethod.REMOTE -> stringResource(R.string.capex_badge_remote) to semantic.cat6
    }
    Text(
        text,
        color = color,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .background(color.copy(alpha = 0.13f), RoundedCornerShape(7.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CapexManualSheet(
    snapshot: CapexSnapshot?,
    onDismiss: () -> Unit,
    onSave: (Map<String, Double?>) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val initial = remember(snapshot?.id) {
        MANUAL_FIELDS.associate { field ->
            val metric = snapshot?.payload?.metrics?.get(field.code)
            // 只回填「手动」值。把云端/AI 的值回填进输入框再保存，会把它转成手动值，
            // 从此永远挡住后续同步——这正是「改用云端」要避免的。
            field.code to if (metric?.method == "manual") editable(metric.value) else ""
        }
    }
    var values by remember(snapshot?.id) { mutableStateOf(initial) }
    var invalid by remember(snapshot?.id) { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 4.dp),
        ) {
            Text(
                stringResource(R.string.capex_manual_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.capex_manual_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            MANUAL_FIELDS.forEach { field ->
                OutlinedTextField(
                    value = values[field.code].orEmpty(),
                    onValueChange = {
                        values = values + (field.code to it)
                        invalid = false
                    },
                    label = { Text(stringResource(field.labelRes)) },
                    suffix = { Text(field.unit) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 7.dp),
                )
            }
            if (invalid) {
                Text(
                    stringResource(R.string.capex_manual_invalid),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = {
                    // 留空 = 清除该字段的手动值（null），下次同步即可由云端补上。
                    val parsed = mutableMapOf<String, Double?>()
                    for (field in MANUAL_FIELDS) {
                        val raw = values[field.code].orEmpty().trim()
                        if (raw.isEmpty()) {
                            parsed[field.code] = null
                            continue
                        }
                        val v = raw.toDoubleOrNull()
                        if (v == null || !v.isFinite()) {
                            invalid = true
                            return@Button
                        }
                        parsed[field.code] = v
                    }
                    onSave(parsed)
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.capex_manual_save), fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
private fun CapexPreviewDialog(
    preview: CapexSnapshot,
    applying: Boolean,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.capex_preview_title)) },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            ) {
                Text(
                    stringResource(R.string.capex_preview_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                listOf(
                    "commercialization" to R.string.capex_layer_commercialization,
                    "financing" to R.string.capex_layer_financing,
                    "token" to R.string.capex_layer_token,
                    "power" to R.string.capex_layer_power,
                ).forEach { (key, titleRes) ->
                    val note = preview.payload.layers[key] ?: return@forEach
                    Spacer(Modifier.height(9.dp))
                    Text(stringResource(titleRes), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(note.summary, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onApply, enabled = !applying) {
                Text(stringResource(R.string.capex_preview_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !applying) {
                Text(stringResource(R.string.capex_preview_cancel))
            }
        },
    )
}

@Composable
private fun CapexSettingsDialog(
    cloudConfigured: Boolean,
    previewBeforeApply: Boolean,
    onPreviewChange: (Boolean) -> Unit,
    serverUrl: String,
    tokenSet: Boolean,
    lastSyncAt: Long?,
    onServerUrlChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onSyncNow: () -> Unit,
    onOpenAiSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    var urlDraft by remember(serverUrl) { mutableStateOf(serverUrl) }
    var tokenDraft by remember { mutableStateOf("") }
    var showToken by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.capex_settings_title)) },
        text = {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .heightIn(max = 420.dp),
            ) {
                // 「更新前先预览」只作用于本地 AI 更新；云端模式下该路径已隐藏。
                if (!cloudConfigured) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.capex_preview_before_apply),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Switch(checked = previewBeforeApply, onCheckedChange = onPreviewChange)
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Text(
                    stringResource(R.string.capex_sync_section),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = urlDraft,
                    onValueChange = { urlDraft = it },
                    label = { Text(stringResource(R.string.capex_server_url)) },
                    placeholder = { Text("https://capex.example.com") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = tokenDraft,
                    onValueChange = { tokenDraft = it },
                    label = { Text(stringResource(R.string.capex_server_token)) },
                    placeholder = {
                        Text(
                            if (tokenSet) stringResource(R.string.capex_server_token_saved)
                            else stringResource(R.string.capex_server_token_empty),
                        )
                    },
                    singleLine = true,
                    visualTransformation = if (showToken) VisualTransformation.None
                    else PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(onClick = { showToken = !showToken }) {
                            Text(
                                stringResource(
                                    if (showToken) R.string.capex_token_hide else R.string.capex_token_show,
                                ),
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            onServerUrlChange(urlDraft)
                            if (tokenDraft.isNotBlank()) {
                                onTokenChange(tokenDraft)
                                tokenDraft = ""
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.capex_server_save))
                    }
                    OutlinedButton(
                        onClick = {
                            onServerUrlChange(urlDraft)
                            if (tokenDraft.isNotBlank()) {
                                onTokenChange(tokenDraft)
                                tokenDraft = ""
                            }
                            onSyncNow()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.capex_sync_now))
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    lastSyncAt?.let { stringResource(R.string.capex_last_sync, formatCapexTime(it)) }
                        ?: stringResource(R.string.capex_never_synced),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!tokenSet) {
                    Text(
                        stringResource(R.string.capex_sync_not_configured),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (!cloudConfigured) {
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = onOpenAiSettings) {
                        Text(stringResource(R.string.capex_ai_settings))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.capex_close)) }
        },
    )
}

private data class ManualField(val code: String, val labelRes: Int, val unit: String)

private val MANUAL_FIELDS = listOf(
    ManualField(CapexMetricCodes.CLOUD_OPERATING_MARGIN, R.string.capex_manual_cloud_margin, "%"),
    ManualField(CapexMetricCodes.EX_FRONTIER_ORDER_GROWTH, R.string.capex_manual_ex_frontier, "%"),
    ManualField(CapexMetricCodes.COREWEAVE_YTM, R.string.capex_manual_coreweave, "%"),
    ManualField(CapexMetricCodes.PJM_CAPACITY_PRICE, R.string.capex_manual_pjm, "$/MW-day"),
    ManualField(CapexMetricCodes.GEV_BACKLOG, R.string.capex_manual_gev, "B"),
    ManualField(CapexMetricCodes.EIA_MONTHLY_ADDITIONS, R.string.capex_manual_eia, "GW"),
)

private fun editable(value: Double?): String = when {
    value == null -> ""
    value == value.toLong().toDouble() -> value.toLong().toString()
    else -> String.format(Locale.US, "%.2f", value)
}

private fun capexNoticeText(context: Context, notice: CapexNotice): String {
    val labels = when (notice) {
        is CapexNotice.Refreshed -> notice.failedCodes
        is CapexNotice.Failed -> notice.failedCodes
        else -> emptySet()
    }.map { context.getString(capexMetricLabelRes(it)) }.joinToString(" / ")

    return when (notice) {
        is CapexNotice.Refreshed -> if (notice.partial && labels.isNotEmpty()) {
            context.getString(R.string.capex_refresh_partial, labels)
        } else {
            context.getString(R.string.capex_refreshed)
        }
        CapexNotice.Updated -> context.getString(R.string.capex_updated)
        CapexNotice.Saved -> context.getString(R.string.capex_saved)
        CapexNotice.Undone -> context.getString(R.string.capex_undone)
        CapexNotice.Synced -> context.getString(R.string.capex_synced)
        CapexNotice.SyncNoUpdate -> context.getString(R.string.capex_sync_no_update)
        is CapexNotice.Failed -> when (notice.failure) {
            CapexFailure.NOT_CONFIGURED -> context.getString(R.string.capex_not_configured)
            CapexFailure.NO_KEY -> context.getString(R.string.capex_no_key)
            CapexFailure.NO_CONSENT -> context.getString(R.string.capex_no_consent)
            CapexFailure.SOURCE_FAILED -> context.getString(R.string.capex_source_failed, labels)
            CapexFailure.AI_FAILED -> context.getString(R.string.capex_ai_failed)
            CapexFailure.AI_INVALID -> context.getString(R.string.capex_ai_invalid)
            CapexFailure.NO_DATA -> context.getString(R.string.capex_no_data)
            CapexFailure.DB_ERROR, CapexFailure.PENDING_MISMATCH -> context.getString(R.string.capex_db_error)
            CapexFailure.REMOTE_NOT_CONFIGURED -> context.getString(R.string.capex_sync_not_configured)
            CapexFailure.REMOTE_INSECURE_URL -> context.getString(R.string.capex_sync_insecure_url)
            CapexFailure.REMOTE_NETWORK, CapexFailure.REMOTE_TIMEOUT ->
                context.getString(R.string.capex_sync_unavailable)
            CapexFailure.REMOTE_UNAUTHORIZED -> context.getString(R.string.capex_sync_unauthorized)
            CapexFailure.REMOTE_FORBIDDEN -> context.getString(R.string.capex_sync_forbidden)
            CapexFailure.REMOTE_RATE_LIMITED -> context.getString(R.string.capex_sync_rate_limited)
            CapexFailure.REMOTE_SERVER_ERROR -> context.getString(R.string.capex_sync_unavailable)
            CapexFailure.REMOTE_TOO_LARGE, CapexFailure.REMOTE_BAD_PAYLOAD ->
                context.getString(R.string.capex_sync_invalid)
            CapexFailure.REMOTE_NO_SNAPSHOT -> context.getString(R.string.capex_sync_no_snapshot)
        }
    }
}

/** 上次同步时间：本地时区的 `MM-dd HH:mm`，只用于显示。 */
private fun formatCapexTime(epochMs: Long): String {
    val zone = java.time.ZoneId.systemDefault()
    val dateTime = java.time.Instant.ofEpochMilli(epochMs).atZone(zone)
    return String.format(
        Locale.getDefault(),
        "%02d-%02d %02d:%02d",
        dateTime.monthValue,
        dateTime.dayOfMonth,
        dateTime.hour,
        dateTime.minute,
    )
}
