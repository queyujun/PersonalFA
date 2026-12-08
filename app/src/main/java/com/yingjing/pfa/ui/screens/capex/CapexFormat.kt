package com.yingjing.pfa.ui.screens.capex

import androidx.annotation.StringRes
import com.yingjing.pfa.R
import com.yingjing.pfa.domain.model.CapexMetric
import com.yingjing.pfa.domain.model.CapexMetricCodes
import java.util.Locale

/** 指标数值的展示格式：单位来自快照，避免把 5.07 和 $52.68 混用。 */
internal fun formatCapexValue(value: Double, unit: String): String = when (unit) {
    "%" -> String.format(Locale.US, "%.2f%%", value)
    "$" -> String.format(Locale.US, "$%.2f", value)
    "$/1M" -> String.format(Locale.US, "$%.2f/1M", value)
    "$/MW-day" -> String.format(Locale.US, "$%.0f", value)
    "\$B" -> String.format(Locale.US, "%.1fB", value)
    "GW" -> String.format(Locale.US, "%.1f GW", value)
    "个" -> String.format(Locale.US, "%.0f", value)
    else -> String.format(Locale.US, "%.2f", value)
}

internal fun formatCapexMetric(metric: CapexMetric?): String =
    metric?.let { formatCapexValue(it.value, it.unit) } ?: "—"

@StringRes
internal fun capexMetricLabelRes(code: String): Int = when (code) {
    CapexMetricCodes.DGS10 -> R.string.capex_metric_dgs10
    CapexMetricCodes.BAA10Y -> R.string.capex_metric_baa10y
    CapexMetricCodes.HY_OAS -> R.string.capex_metric_hy_oas
    CapexMetricCodes.IG_OAS -> R.string.capex_metric_ig_oas
    CapexMetricCodes.CRWV -> R.string.capex_metric_crwv
    CapexMetricCodes.ORCL -> R.string.capex_metric_orcl
    CapexMetricCodes.HYG -> R.string.capex_metric_hyg
    CapexMetricCodes.OBDC -> R.string.capex_metric_obdc
    CapexMetricCodes.ARCC -> R.string.capex_metric_arcc
    CapexMetricCodes.TOKEN_MEDIAN -> R.string.capex_metric_token_median
    CapexMetricCodes.TOKEN_MODELS -> R.string.capex_metric_token_models
    CapexMetricCodes.CLOUD_OPERATING_MARGIN -> R.string.capex_manual_cloud_margin
    CapexMetricCodes.EX_FRONTIER_ORDER_GROWTH -> R.string.capex_manual_ex_frontier
    CapexMetricCodes.COREWEAVE_YTM -> R.string.capex_manual_coreweave
    CapexMetricCodes.PJM_CAPACITY_PRICE -> R.string.capex_manual_pjm
    CapexMetricCodes.GEV_BACKLOG -> R.string.capex_manual_gev
    CapexMetricCodes.EIA_MONTHLY_ADDITIONS -> R.string.capex_manual_eia
    else -> R.string.capex_metric_missing
}
