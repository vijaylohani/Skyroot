package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AgentSettings
import com.example.model.CloudProvider
import com.example.model.ExecutionMode
import com.example.model.GeminiModelTier
import com.example.model.LocalModelPreset
import com.example.model.RoutingMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "skyroot_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val EXECUTION_MODE = stringPreferencesKey("execution_mode")
        val LOCAL_SERVER_URL = stringPreferencesKey("local_server_url")
        val TERMUX_WS_URL = stringPreferencesKey("termux_ws_url")
        val LOCAL_PRESET = stringPreferencesKey("local_preset")
        val ROUTING_MODE = stringPreferencesKey("routing_mode")
        val CLOUD_PROVIDER = stringPreferencesKey("cloud_provider")
        val GEMINI_MODEL_TIER = stringPreferencesKey("gemini_model_tier")
        val CUSTOM_CLOUD_URL = stringPreferencesKey("custom_cloud_url")
        val CUSTOM_CLOUD_MODEL = stringPreferencesKey("custom_cloud_model")
        val CUSTOM_CLOUD_API_KEY = stringPreferencesKey("custom_cloud_api_key")
        val XML_FIRST_VISION_SECOND = booleanPreferencesKey("xml_first_vision_second")
        val CHANGE_GATED_CAPTURE = booleanPreferencesKey("change_gated_capture")
        val SAFETY_GATE_ENABLED = booleanPreferencesKey("safety_gate_enabled")
        val USE_PERSISTENT_SU = booleanPreferencesKey("use_persistent_su")
        val TOUCH_PAUSE_ENABLED = booleanPreferencesKey("touch_pause_enabled")
        val GLOWING_EDGE = booleanPreferencesKey("glowing_edge")
        val LIVE_BRAIN_PILL = booleanPreferencesKey("live_brain_pill")
        val TAP_RIPPLE = booleanPreferencesKey("tap_ripple")
        val FLOATING_MIC_ORB = booleanPreferencesKey("floating_mic_orb")
        val VOLUME_DOUBLE_PRESS_STOP = booleanPreferencesKey("volume_double_press_stop")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
        val VOICE_REPLIES_ENABLED = booleanPreferencesKey("voice_replies_enabled")
        val PRIVACY_SHIELD_ENABLED = booleanPreferencesKey("privacy_shield_enabled")
    }

    val settingsFlow: Flow<AgentSettings> = context.dataStore.data.map { prefs ->
        decodeSettings(prefs)
    }

    suspend fun updateSettings(transform: (AgentSettings) -> AgentSettings) {
        context.dataStore.edit { prefs ->
            val updated = transform(decodeSettings(prefs))
            prefs[Keys.EXECUTION_MODE] = updated.executionMode.name
            prefs[Keys.LOCAL_SERVER_URL] = updated.localServerUrl
            prefs[Keys.TERMUX_WS_URL] = updated.termuxWsUrl
            prefs[Keys.LOCAL_PRESET] = updated.localPreset.name
            prefs[Keys.ROUTING_MODE] = updated.routingMode.name
            prefs[Keys.CLOUD_PROVIDER] = updated.cloudProvider.name
            prefs[Keys.GEMINI_MODEL_TIER] = updated.geminiModelTier.name
            prefs[Keys.CUSTOM_CLOUD_URL] = updated.customCloudUrl
            prefs[Keys.CUSTOM_CLOUD_MODEL] = updated.customCloudModel
            prefs[Keys.CUSTOM_CLOUD_API_KEY] = updated.customCloudApiKey
            prefs[Keys.XML_FIRST_VISION_SECOND] = updated.xmlFirstVisionSecond
            prefs[Keys.CHANGE_GATED_CAPTURE] = updated.changeGatedCapture
            prefs[Keys.SAFETY_GATE_ENABLED] = updated.safetyGateEnabled
            prefs[Keys.USE_PERSISTENT_SU] = updated.usePersistentSuShell
            prefs[Keys.TOUCH_PAUSE_ENABLED] = updated.touchPauseEnabled
            prefs[Keys.GLOWING_EDGE] = updated.glowingEdgeEnabled
            prefs[Keys.LIVE_BRAIN_PILL] = updated.liveBrainPillEnabled
            prefs[Keys.TAP_RIPPLE] = updated.tapRippleEnabled
            prefs[Keys.FLOATING_MIC_ORB] = updated.floatingMicOrbEnabled
            prefs[Keys.VOLUME_DOUBLE_PRESS_STOP] = updated.volumeDoublePressStop
            prefs[Keys.WAKE_WORD_ENABLED] = updated.wakeWordEnabled
            prefs[Keys.VOICE_REPLIES_ENABLED] = updated.voiceRepliesEnabled
            prefs[Keys.PRIVACY_SHIELD_ENABLED] = updated.privacyShieldEnabled
        }
    }

    private fun decodeSettings(prefs: Preferences): AgentSettings = AgentSettings(
        executionMode = prefs[Keys.EXECUTION_MODE]?.let { runCatching { ExecutionMode.valueOf(it) }.getOrNull() }
            ?: ExecutionMode.DRIVE,
        localServerUrl = prefs[Keys.LOCAL_SERVER_URL] ?: "http://127.0.0.1:8080/v1/chat/completions",
        termuxWsUrl = prefs[Keys.TERMUX_WS_URL] ?: "ws://127.0.0.1:8765/ws",
        localPreset = prefs[Keys.LOCAL_PRESET]?.let { runCatching { LocalModelPreset.valueOf(it) }.getOrNull() }
            ?: LocalModelPreset.QWEN_1_5B,
        routingMode = prefs[Keys.ROUTING_MODE]?.let { runCatching { RoutingMode.valueOf(it) }.getOrNull() }
            ?: RoutingMode.HYBRID_AUTO,
        cloudProvider = prefs[Keys.CLOUD_PROVIDER]?.let { runCatching { CloudProvider.valueOf(it) }.getOrNull() }
            ?: CloudProvider.GEMINI_FLASH,
        geminiModelTier = prefs[Keys.GEMINI_MODEL_TIER]?.let { runCatching { GeminiModelTier.valueOf(it) }.getOrNull() }
            ?: GeminiModelTier.FLASH_LITE,
        customCloudUrl = prefs[Keys.CUSTOM_CLOUD_URL] ?: "https://api.groq.com/openai/v1/chat/completions",
        customCloudModel = prefs[Keys.CUSTOM_CLOUD_MODEL] ?: "llama-3.3-70b-versatile",
        customCloudApiKey = prefs[Keys.CUSTOM_CLOUD_API_KEY] ?: "",
        xmlFirstVisionSecond = prefs[Keys.XML_FIRST_VISION_SECOND] ?: true,
        changeGatedCapture = prefs[Keys.CHANGE_GATED_CAPTURE] ?: true,
        safetyGateEnabled = prefs[Keys.SAFETY_GATE_ENABLED] ?: true,
        usePersistentSuShell = prefs[Keys.USE_PERSISTENT_SU] ?: true,
        touchPauseEnabled = prefs[Keys.TOUCH_PAUSE_ENABLED] ?: true,
        glowingEdgeEnabled = prefs[Keys.GLOWING_EDGE] ?: true,
        liveBrainPillEnabled = prefs[Keys.LIVE_BRAIN_PILL] ?: true,
        tapRippleEnabled = prefs[Keys.TAP_RIPPLE] ?: true,
        floatingMicOrbEnabled = prefs[Keys.FLOATING_MIC_ORB] ?: false,
        volumeDoublePressStop = prefs[Keys.VOLUME_DOUBLE_PRESS_STOP] ?: true,
        wakeWordEnabled = prefs[Keys.WAKE_WORD_ENABLED] ?: true,
        voiceRepliesEnabled = prefs[Keys.VOICE_REPLIES_ENABLED] ?: true,
        privacyShieldEnabled = prefs[Keys.PRIVACY_SHIELD_ENABLED] ?: true
    )
}
