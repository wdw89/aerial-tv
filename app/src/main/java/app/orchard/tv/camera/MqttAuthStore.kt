package app.orchard.tv.camera

import android.content.Context
import androidx.core.content.edit
import java.util.UUID

/** The Xiaomi OAuth state for the cloud MQTT broker; tokens are null until authorized. */
data class MqttAuth(
    val deviceId: String,
    val region: String,
    val accessToken: String?,
    val refreshToken: String?,
    val expiresAt: Long,
    val lifetimeMs: Long,
    val needsReauth: Boolean,
) {
    val authorized: Boolean get() = !accessToken.isNullOrEmpty()
    val expiresInSeconds: Long get() = ((expiresAt - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
    val refreshDue: Boolean get() = authorized && System.currentTimeMillis() >= expiresAt - (lifetimeMs * (1.0 - XiaomiOAuth.REFRESH_AT)).toLong()
}

/**
 * The MQTT OAuth tokens, encrypted with a key that never leaves the Android Keystore (the same
 * approach as mxiang's SecureStore). Kept apart from the Mi Home session: the two tokens serve
 * different Xiaomi APIs and cannot replace each other (design.md, decisions 3 and the 1.3 probe).
 *
 * The device id is not a secret; it is needed before authorization and is kept in plain text.
 */
object MqttAuthStore {
    private const val PREFS = "camera_alert_auth"
    private const val KEY_ALIAS = "aerial_camera_mqtt"

    private const val KEY_DEVICE = "device_id"
    private const val KEY_REGION = "region"
    private const val KEY_ACCESS = "access_token"
    private const val KEY_REFRESH = "refresh_token"
    private const val KEY_EXPIRES = "expires_at"
    private const val KEY_LIFETIME = "lifetime_ms"
    private const val KEY_REAUTH = "needs_reauth"

    fun deviceId(context: Context): String {
        val prefs = prefs(context)
        prefs.getString(KEY_DEVICE, null)?.let { return it }
        val id = "ha." + UUID.randomUUID().toString().replace("-", "")
        prefs.edit { putString(KEY_DEVICE, id) }
        return id
    }

    fun load(context: Context): MqttAuth {
        val prefs = prefs(context)
        val device = deviceId(context)
        val region = prefs.getString(KEY_REGION, null) ?: "cn"
        val access = prefs.getString(KEY_ACCESS, null)?.let { KeystoreSecret.decrypt(KEY_ALIAS, it) }
        val refresh = prefs.getString(KEY_REFRESH, null)?.let { KeystoreSecret.decrypt(KEY_ALIAS, it) }
        return MqttAuth(
            deviceId = device,
            region = region,
            accessToken = access,
            refreshToken = refresh,
            expiresAt = prefs.getLong(KEY_EXPIRES, 0L),
            lifetimeMs = prefs.getLong(KEY_LIFETIME, 0L),
            needsReauth = prefs.getBoolean(KEY_REAUTH, false),
        )
    }

    fun save(context: Context, region: String, accessToken: String, refreshToken: String?, expiresInSeconds: Long) {
        val now = System.currentTimeMillis()
        val lifetime = (expiresInSeconds * 1000).coerceAtLeast(60_000)
        prefs(context).edit {
            putString(KEY_REGION, region)
            putString(KEY_ACCESS, KeystoreSecret.encrypt(KEY_ALIAS, accessToken))
            if (!refreshToken.isNullOrEmpty()) putString(KEY_REFRESH, KeystoreSecret.encrypt(KEY_ALIAS, refreshToken))
            putLong(KEY_EXPIRES, now + lifetime)
            putLong(KEY_LIFETIME, lifetime)
            putBoolean(KEY_REAUTH, false)
        }
        CameraAuthState.changed()
    }

    fun markNeedsReauth(context: Context, needed: Boolean) {
        prefs(context).edit { putBoolean(KEY_REAUTH, needed) }
        CameraAuthState.changed()
    }

    fun clear(context: Context) {
        prefs(context).edit {
            remove(KEY_ACCESS)
            remove(KEY_REFRESH)
            remove(KEY_EXPIRES)
            remove(KEY_LIFETIME)
            remove(KEY_REAUTH)
        }
        CameraAuthState.changed()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
