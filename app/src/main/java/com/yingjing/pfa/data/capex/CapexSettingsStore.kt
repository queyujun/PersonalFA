package com.yingjing.pfa.data.capex

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.capexDataStore by preferencesDataStore(name = "capex_settings")

/** AI 资本开支页的本地设置（目前只有「更新前先预览」）。 */
interface CapexSettingsStore {
    val previewBeforeApply: Flow<Boolean>
    suspend fun setPreviewBeforeApply(value: Boolean)
}

@Singleton
class CapexSettingsStoreImpl @Inject constructor(
    @ApplicationContext private val context: Context,
) : CapexSettingsStore {

    override val previewBeforeApply: Flow<Boolean> =
        context.capexDataStore.data.map { it[PREVIEW] ?: false }

    override suspend fun setPreviewBeforeApply(value: Boolean) {
        context.capexDataStore.edit { it[PREVIEW] = value }
    }

    private companion object {
        val PREVIEW = booleanPreferencesKey("preview_before_apply")
    }
}
