package com.yingjing.pfa.domain.model

/** 持仓估值与收益计算（纯函数，可单元测试）。金额均为持仓自身币种。 */
object HoldingValue {

    private const val MS_PER_DAY = 86_400_000.0
    private const val DAYS_PER_YEAR = 365.0

    /** 当前市值；负债返回负值。 */
    fun currentValue(holding: Holding, nowMs: Long): Double = when (holding.type) {
        AssetType.A_SHARE,
        AssetType.HK_STOCK,
        AssetType.US_STOCK,
        AssetType.GOLD_ETF,
        AssetType.PHYSICAL_GOLD,
        AssetType.BOND_ETF,
        AssetType.CRYPTO,
        AssetType.OTC_FUND ->
            (holding.quantity ?: 0.0) * (holding.currentPrice ?: holding.costPrice ?: 0.0)

        AssetType.ACCOUNT_CASH,
        AssetType.EQUITY -> holding.manualValue ?: 0.0

        // 其他：开启折旧时按直线法逐日折算，否则就是录入值本身。
        AssetType.MISC ->
            if (holding.depreciable == true) depreciatedValue(holding, nowMs) else holding.manualValue ?: 0.0

        AssetType.REAL_ESTATE ->
            // 开启指数估算且已有 sync 派生值时取估算值，否则回退录入值
            if (holding.autoEstimate == true && holding.estimatedValue != null) holding.estimatedValue ?: 0.0
            else holding.manualValue ?: 0.0

        AssetType.DEPOSIT ->
            depositValue(holding, nowMs)

        AssetType.LIABILITY ->
            -(holding.manualValue ?: 0.0)
    }

    /** 存款按年化利率每日单利计息：本金 + 本金 × 年化 × 天数/365。 */
    fun depositValue(holding: Holding, nowMs: Long): Double {
        val principal = holding.manualValue ?: 0.0
        val rate = (holding.annualRatePercent ?: 0.0) / 100.0
        val start = holding.startDateEpochMs ?: nowMs
        val days = ((nowMs - start).coerceAtLeast(0L)) / MS_PER_DAY
        return principal + principal * rate * (days / DAYS_PER_YEAR)
    }

    /**
     * 其他(MISC)的折旧现值：直线法。
     *
     * `现值 = 原值 × (1 − 年折旧率 × 已过年数)`，下限 0（折到零就停在零）。
     * 与存款计息同样按 365 天/年折算，`manualValue` 视作原值，`annualRatePercent`
     * 是年折旧率，`startDateEpochMs` 是折旧起算日（缺失时按今天起算，即不折旧）。
     */
    fun depreciatedValue(holding: Holding, nowMs: Long): Double {
        val original = holding.manualValue ?: 0.0
        val rate = (holding.annualRatePercent ?: 0.0) / 100.0
        if (rate <= 0.0) return original
        val start = holding.startDateEpochMs ?: nowMs
        val years = ((nowMs - start).coerceAtLeast(0L)) / MS_PER_DAY / DAYS_PER_YEAR
        return (original * (1.0 - rate * years)).coerceAtLeast(0.0)
    }

    /** 持仓收益 = 现值 − 成本；无成本信息返回 null。 */
    fun profit(holding: Holding, nowMs: Long): Double? = when (holding.type) {
        AssetType.A_SHARE,
        AssetType.HK_STOCK,
        AssetType.US_STOCK,
        AssetType.GOLD_ETF,
        AssetType.PHYSICAL_GOLD,
        AssetType.BOND_ETF,
        AssetType.CRYPTO,
        AssetType.OTC_FUND -> {
            val cost = holding.costPrice ?: return null
            val quantity = holding.quantity ?: 0.0
            currentValue(holding, nowMs) - cost * quantity
        }
        AssetType.EQUITY -> {
            val cost = holding.costPrice ?: return null
            (holding.manualValue ?: 0.0) - cost
        }
        AssetType.REAL_ESTATE -> {
            // 开启指数估算时收益 = 估算现值 − 录入基准值；否则无成本口径，返回 null
            if (holding.autoEstimate == true && holding.estimatedValue != null && holding.manualValue != null) {
                holding.estimatedValue - holding.manualValue
            } else {
                null
            }
        }
        else -> null
    }
}
