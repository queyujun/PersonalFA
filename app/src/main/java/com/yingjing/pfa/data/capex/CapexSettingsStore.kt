package com.yingjing.pfa.data.capex

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.yingjing.pfa.core.security.AiSecretStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.capexDataStore by preferencesDataStore(name = "capex_settings")

/** 云端同步的持久状态（不含 token；token 走 [AiSecretStore] 加密存储）。 */
data class CapexSyncState(
    val serverUrl: String = "",
    val lastRemoteEtag: String? = null,
    val lastRemoteGeneratedAt: String? = null,
    val lastSyncAt: Long? = null,
)

/** AI 资本开支页的本地设置：预览开关 + 云端同步配置。 */
interface CapexSettingsStore {
    val previewBeforeApply: Flow<Boolean>
    suspend fun setPreviewBeforeApply(value: Boolean)

    val syncState: Flow<CapexSyncState>
    suspend fun setServerUrl(url: String)

    /** 同步成功后记录 watermark 与 ETag。 */
    suspend fun recordSyncSuccess(etag: String?, generatedAt: String?, atMs: Long)

    /** 撤销快照后清 watermark 与 ETag，否则那份远端快照再也拉不回来。 */
    suspend fun clearRemoteWatermark()

    /** 读取云端 token 明文；未配置返回 null。 */
    suspend fun syncToken(): String?
    suspend fun setSyncToken(value: String)
    suspend fun clearSyncToken(): Boolean
}

@Singleton
class CapexSettingsStoreImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secretStore: AiSecretStore,
) : CapexSettingsStore {

    override val previewBeforeApply: Flow<Boolean> =
        context.capexDataStore.data.map { it[PREVIEW] ?: false }

    override suspend fun setPreviewBeforeApply(value: Boolean) {
        context.capexDataStore.edit { it[PREVIEW] = value }
    }

    override val syncState: Flow<CapexSyncState> =
        context.capexDataStore.data.map {
            CapexSyncState(
                serverUrl = it[SERVER_URL].orEmpty(),
                lastRemoteEtag = it[REMOTE_ETAG]?.takeIf(String::isNotBlank),
                lastRemoteGeneratedAt = it[REMOTE_GENERATED_AT]?.takeIf(String::isNotBlank),
                lastSyncAt = it[LAST_SYNC_AT]?.takeIf { at -> at > 0 },
            )
        }

    override suspend fun setServerUrl(url: String) {
        context.capexDataStore.edit { it[SERVER_URL] = url.trim().trimEnd('/') }
    }

    override suspend fun recordSyncSuccess(etag: String?, generatedAt: String?, atMs: Long) {
        context.capexDataStore.edit {
            it[REMOTE_ETAG] = etag.orEmpty()
            it[REMOTE_GENERATED_AT] = generatedAt.orEmpty()
            it[LAST_SYNC_AT] = atMs
        }
    }

    override suspend fun clearRemoteWatermark() {
        context.capexDataStore.edit {
            it.remove(REMOTE_ETAG)
            it.remove(REMOTE_GENERATED_AT)
            it.remove(LAST_SYNC_AT)
        }
    }

    override suspend fun syncToken(): String? = secretStore.read(SYNC_SECRET_ID)

    override suspend fun setSyncToken(value: String) {
        if (value.isBlank()) secretStore.clear(SYNC_SECRET_ID) else secretStore.write(SYNC_SECRET_ID, value)
    }

    override suspend fun clearSyncToken(): Boolean {
        secretStore.clear(SYNC_SECRET_ID)
        return true
    }

    private companion object {
        val PREVIEW = booleanPreferencesKey("preview_before_apply")
        val SERVER_URL = stringPreferencesKey("sync_server_url")
        val REMOTE_ETAG = stringPreferencesKey("sync_remote_etag")
        val REMOTE_GENERATED_AT = stringPreferencesKey("sync_remote_generated_at")
        val LAST_SYNC_AT = longPreferencesKey("sync_last_at")

        /** 复用加密密钥库；该 id 与 AI 档案 id 空间独立，不会冲突。 */
        const val SYNC_SECRET_ID = "capex_sync"
    }
}
