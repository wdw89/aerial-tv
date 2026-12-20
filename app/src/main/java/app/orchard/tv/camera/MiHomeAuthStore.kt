package app.orchard.tv.camera

import android.content.Context
import androidx.core.content.edit

/** The Mi Home account used to obtain camera stream keys; separate from the MQTT OAuth token. */
data class MiHomeAuth(val userId: String, val region: String, val token: String)

object MiHomeAuthStore {
    private const val PREFS = "camera_alert_mihome"
    private const val KEY_ALIAS = "aerial_camera_mihome"
    private const val KEY_USER = "user_id"
    private const val KEY_REGION = "region"
    private const val KEY_TOKEN = "token"
    private const val KEY_REAUTH = "needs_reauth"

    fun load(context: Context): MiHomeAuth? {
        val prefs = prefs(context)
        val user = prefs.getString(KEY_USER, null) ?: return null
        val token = prefs.getString(KEY_TOKEN, null)?.let { KeystoreSecret.decrypt(KEY_ALIAS, it) } ?: return null
        return MiHomeAuth(user, prefs.getString(KEY_REGION, null) ?: "cn", token)
    }

    fun needsReauth(context: Context): Boolean = prefs(context).getBoolean(KEY_REAUTH, false)

    fun markNeedsReauth(context: Context, needed: Boolean) {
        prefs(context).edit { putBoolean(KEY_REAUTH, needed) }
        CameraAuthState.changed()
    }

    fun save(context: Context, auth: MiHomeAuth) {
        prefs(context).edit {
            putString(KEY_USER, auth.userId)
            putString(KEY_REGION, auth.region)
            putString(KEY_TOKEN, KeystoreSecret.encrypt(KEY_ALIAS, auth.token))
            putBoolean(KEY_REAUTH, false)
        }
        CameraAuthState.changed()
    }

    fun clear(context: Context) {
        prefs(context).edit { remove(KEY_USER); remove(KEY_REGION); remove(KEY_TOKEN); remove(KEY_REAUTH) }
        CameraAuthState.changed()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
