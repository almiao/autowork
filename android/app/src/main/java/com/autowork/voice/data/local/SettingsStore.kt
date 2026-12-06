package com.autowork.voice.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AppSettings(
    val serverBaseUrl: String = DEFAULT_SERVER_BASE_URL,
    val apiToken: String = "",
    val autoUploadEnabled: Boolean = true,
    val wifiOnlyUpload: Boolean = false,
    val autoRecordOnLaunch: Boolean = true,
    val segmentDurationMinutes: Int = DEFAULT_SEGMENT_MINUTES,
    val localRetentionDays: Int = DEFAULT_RETENTION_DAYS,
    val pauseOnPhoneCall: Boolean = true,
) {
    val isServerConfigured: Boolean
        get() = serverBaseUrl.isNotBlank() && apiToken.isNotBlank()

    companion object {
        const val DEFAULT_SERVER_BASE_URL = "https://www.envready.icu:8443"
        const val DEFAULT_SEGMENT_MINUTES = 10
        const val DEFAULT_RETENTION_DAYS = 7
    }
}

class SettingsStore(context: Context) {
    private val plainPrefs: SharedPreferences =
        context.getSharedPreferences("autowork_settings", Context.MODE_PRIVATE)

    private val securePrefs: SharedPreferences = createSecurePrefs(context)

    private val _settings = MutableStateFlow(readSnapshot())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun current(): AppSettings = _settings.value

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        val normalizedUrl = next.serverBaseUrl.trim().trimEnd('/')
        val clampedSegment = next.segmentDurationMinutes.coerceIn(1, 60)
        val clampedRetention = next.localRetentionDays.coerceIn(0, 365)
        val sanitized = next.copy(
            serverBaseUrl = normalizedUrl,
            apiToken = next.apiToken.trim(),
            segmentDurationMinutes = clampedSegment,
            localRetentionDays = clampedRetention,
        )

        plainPrefs.edit()
            .putString(KEY_SERVER_URL, sanitized.serverBaseUrl)
            .putBoolean(KEY_AUTO_UPLOAD, sanitized.autoUploadEnabled)
            .putBoolean(KEY_WIFI_ONLY, sanitized.wifiOnlyUpload)
            .putBoolean(KEY_AUTO_RECORD_ON_LAUNCH, sanitized.autoRecordOnLaunch)
            .putInt(KEY_SEGMENT_MINUTES, sanitized.segmentDurationMinutes)
            .putInt(KEY_RETENTION_DAYS, sanitized.localRetentionDays)
            .putBoolean(KEY_PAUSE_ON_CALL, sanitized.pauseOnPhoneCall)
            .apply()

        securePrefs.edit()
            .putString(KEY_API_TOKEN, sanitized.apiToken)
            .apply()

        _settings.value = sanitized
    }

    private fun readSnapshot(): AppSettings = AppSettings(
        serverBaseUrl = plainPrefs.getString(KEY_SERVER_URL, AppSettings.DEFAULT_SERVER_BASE_URL)
            ?: AppSettings.DEFAULT_SERVER_BASE_URL,
        apiToken = securePrefs.getString(KEY_API_TOKEN, "") ?: "",
        autoUploadEnabled = plainPrefs.getBoolean(KEY_AUTO_UPLOAD, true),
        wifiOnlyUpload = plainPrefs.getBoolean(KEY_WIFI_ONLY, false),
        autoRecordOnLaunch = plainPrefs.getBoolean(KEY_AUTO_RECORD_ON_LAUNCH, true),
        segmentDurationMinutes = plainPrefs.getInt(
            KEY_SEGMENT_MINUTES,
            AppSettings.DEFAULT_SEGMENT_MINUTES,
        ),
        localRetentionDays = plainPrefs.getInt(
            KEY_RETENTION_DAYS,
            AppSettings.DEFAULT_RETENTION_DAYS,
        ),
        pauseOnPhoneCall = plainPrefs.getBoolean(KEY_PAUSE_ON_CALL, true),
    )

    private fun createSecurePrefs(context: Context): SharedPreferences = runCatching {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "autowork_secure_settings",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse {
        // Fallback if keystore is temporarily unavailable during direct-boot
        context.getSharedPreferences("autowork_secure_fallback", Context.MODE_PRIVATE)
    }

    companion object {
        private const val KEY_SERVER_URL = "server_base_url"
        private const val KEY_API_TOKEN = "api_token"
        private const val KEY_AUTO_UPLOAD = "auto_upload_enabled"
        private const val KEY_WIFI_ONLY = "wifi_only_upload"
        private const val KEY_AUTO_RECORD_ON_LAUNCH = "auto_record_on_launch"
        private const val KEY_SEGMENT_MINUTES = "segment_duration_minutes"
        private const val KEY_RETENTION_DAYS = "local_retention_days"
        private const val KEY_PAUSE_ON_CALL = "pause_on_phone_call"
    }
}
