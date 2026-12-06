package app.orchard.tv.camera

import android.content.Context
import android.util.Base64
import app.orchard.tv.camera.CameraBridge.errorText
import app.orchard.tv.camera.CameraBridge.isOk
import org.json.JSONObject

sealed interface MiHomeLoginResult {
    data class Success(val auth: MiHomeAuth) : MiHomeLoginResult
    data class Captcha(val png: ByteArray) : MiHomeLoginResult
    data class Verify(val phone: String, val email: String) : MiHomeLoginResult
    data class Failure(val message: String) : MiHomeLoginResult
}

/**
 * Mi Home's service login, through the Go bridge: password, captcha, two-step verification and
 * session restore. The resulting token is only for `miss_get_vendor` and the device list; the
 * cloud MQTT uses the separate OAuth token (see XiaomiOAuth).
 */
object MiHomeSession {
    @Volatile private var restored = false

    fun isRestored(): Boolean = restored

    fun begin(context: Context, user: String, password: String, region: String): MiHomeLoginResult {
        val response = CameraBridge.call(
            "login.begin",
            JSONObject().put("username", user).put("password", password).put("region", region),
        )
        return handle(context, response, region)
    }

    fun captcha(context: Context, code: String, region: String): MiHomeLoginResult {
        val response = CameraBridge.call("login.captcha", JSONObject().put("code", code))
        return handle(context, response, region)
    }

    fun verify(context: Context, ticket: String, region: String): MiHomeLoginResult {
        val response = CameraBridge.call("login.verify", JSONObject().put("ticket", ticket))
        return handle(context, response, region)
    }

    /** Restores a session from a pass token captured from a Xiaomi account login (TV sign-in). */
    fun restoreWithToken(context: Context, userId: String, token: String, region: String): MiHomeLoginResult {
        val response = CameraBridge.call(
            "login.token",
            JSONObject().put("user_id", userId).put("region", region).put("token", token),
        )
        val result = handle(context, response, region)
        if (result is MiHomeLoginResult.Failure) {
            restored = false
            MiHomeAuthStore.markNeedsReauth(context, true)
        } else {
            restored = true
        }
        return result
    }

    /** Restores the saved session; a rejected token comes back as Failure and needs a new login. */
    fun restore(context: Context): MiHomeLoginResult {
        val saved = MiHomeAuthStore.load(context) ?: return MiHomeLoginResult.Failure("not signed in")
        val response = CameraBridge.call(
            "login.token",
            JSONObject().put("user_id", saved.userId).put("region", saved.region).put("token", saved.token),
        )
        val result = handle(context, response, saved.region)
        if (result is MiHomeLoginResult.Failure) {
            restored = false
            MiHomeAuthStore.markNeedsReauth(context, true)
        } else {
            restored = true
        }
        return result
    }

    /** Every camera on the account, as Xiaomi lists it. The caller decides which to keep. */
    fun devices(context: Context): List<CameraDevice> {
        val saved = MiHomeAuthStore.load(context) ?: return emptyList()
        val response = CameraBridge.call("device.list", JSONObject().put("user_id", saved.userId))
        if (!response.isOk()) return emptyList()
        val array = response.optJSONArray("devices") ?: return emptyList()
        val result = mutableListOf<CameraDevice>()
        for (i in 0 until array.length()) {
            val device = array.getJSONObject(i)
            val model = device.optString("model")
            if (!model.contains(".camera.") && !model.contains(".cateye.")) continue
            result += CameraDevice(
                did = device.optString("did"),
                name = device.optString("name"),
                model = model,
                ip = device.optString("ip"),
            )
        }
        return result
    }

    fun clear(context: Context) = MiHomeAuthStore.clear(context)

    private fun handle(context: Context, response: JSONObject, region: String): MiHomeLoginResult {
        if (!response.isOk()) return MiHomeLoginResult.Failure(response.errorText())
        return when (response.optString("status")) {
            "success" -> {
                val account = response.getJSONObject("account")
                val auth = MiHomeAuth(account.optString("user_id"), account.optString("region", region), account.optString("token"))
                MiHomeAuthStore.save(context, auth)
                restored = true
                MiHomeLoginResult.Success(auth)
            }
            "captcha" -> MiHomeLoginResult.Captcha(Base64.decode(response.optString("captcha_png"), Base64.DEFAULT))
            "verify" -> MiHomeLoginResult.Verify(response.optString("verify_phone"), response.optString("verify_email"))
            else -> MiHomeLoginResult.Failure("unexpected login status")
        }
    }
}
