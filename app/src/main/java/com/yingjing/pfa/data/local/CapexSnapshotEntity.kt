package com.yingjing.pfa.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * AI 资本开支快照（v15 新增）。每次「AI 更新」「手动保存」「只刷新行情」写一行，
 * 保留历史用于撤销与回溯；payloadJson 为 [com.yingjing.pfa.domain.model.CapexPayload]。
 *
 * 属研究数据缓存：不含用户身份/持仓；可随备份恢复，也可整表重建。
 */
@Entity(
    tableName = "capex_snapshots",
    indices = [Index("createdAt")],
)
data class CapexSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val createdAt: Long,
    val asOfEpochDay: Long,
    /** AUTO / AI / MANUAL，见 [com.yingjing.pfa.domain.model.CapexMethod]。 */
    val method: String,
    val payloadJson: String,
    val model: String? = null,
    val summary: String? = null,
)
