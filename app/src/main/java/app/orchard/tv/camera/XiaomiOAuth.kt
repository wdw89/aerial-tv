package app.orchard.tv.camera

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

class OAuthException(message: String) : Exception(message)

/**
 * Xiaomi's OAuth2 endpoints for the cloud MQTT broker, as used by the Home Assistant integration
 * and the PC listener in `E:\Github\TV\Mijia\tools\xiaomi_mqtt_test.py`.
 *
 * The redirect target does not exist: after approving, the viewer copies the `?code=` from the
 * failed `homeassistant.local` address back into Aerial. The CN OAuth host has no `cn.` prefix.
 */
object XiaomiOAuth {
    const val CLIENT_ID = "2882303761520251711"
    const val REDIRECT = "http://homeassistant.local:8123"
    const val REFRESH_AT = 0.7
    private const val USER_AGENT = "ha_xiaomi_home/aerial"

    fun oauthHost(region: String): String = if (region == "cn") "ha.api.io.mi.com" else "$region.ha.api.io.mi.com"

    fun brokerHost(region: String): String = "$region-ha.mqtt.io.mi.com"

    fun stateFor(deviceId: String): String =
        MessageDigest.getInstance("SHA-1").digest("d=$deviceId".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun authUrl(deviceId: String): String = "https://account.xiaomi.com/oauth2/authorize?" + query(
        "client_id" to CLIENT_ID,
        "response_type" to "code",
        "redirect_uri" to REDIRECT,
        "device_id" to deviceId,
        "state" to stateFor(deviceId),
    )

    /** Exchanges the pasted `?code=` for an access token and keeps it encrypted. */
    fun exchange(context: Context, code: String, region: String): MqttAuth {
        val clean = code.trim().split("code=").last().split("&").first().trim()
        if (clean.isEmpty()) throw OAuthException("empty authorization code")
        val deviceId = MqttAuthStore.deviceId(context)
        val result = try {
            tokenRequest(
                region,
                JSONObject()
                    .put("client_id", CLIENT_ID)
                    .put("redirect_uri", REDIRECT)
                    .put("code", clean)
                    .put("device_id", deviceId),
            )
        } catch (e: RejectedRefresh) {
            throw OAuthException("authorization code rejected")
        }
        MqttAuthStore.save(
            context,
            region,
            result.getString("access_token"),
            result.optString("refresh_token").takeIf { it.isNotEmpty() },
            result.optLong("expires_in", 259_200L),
        )
        return MqttAuthStore.load(context)
    }

    /**
     * Refreshes at about 70% of the token's life, or on [force]. A rejected refresh marks the
     * store as needing authorization again; a network failure does not (the next pass retries).
     */
    fun refreshIfNeeded(context: Context, force: Boolean = false): MqttAuth {
        val before = MqttAuthStore.load(context)
        val refresh = before.refreshToken
        if (refresh.isNullOrEmpty()) {
            if (before.authorized) MqttAuthStore.markNeedsReauth(context, true)
            throw OAuthException("no refresh token; authorize again")
        }
        if (!force && !before.refreshDue) return before
        val result = try {
            tokenRequest(
                before.region,
                JSONObject()
                    .put("client_id", CLIENT_ID)
                    .put("redirect_uri", REDIRECT)
                    .put("refresh_token", refresh)
                    .put("region", before.region),
            )
        } catch (e: RejectedRefresh) {
            MqttAuthStore.markNeedsReauth(context, true)
            throw OAuthException("refresh rejected; authorize again")
        }
        MqttAuthStore.save(
            context,
            before.region,
            result.getString("access_token"),
            result.optString("refresh_token").takeIf { it.isNotEmpty() } ?: refresh,
            result.optLong("expires_in", 259_200L),
        )
        return MqttAuthStore.load(context)
    }

    private class RejectedRefresh : Exception()

    private fun tokenRequest(region: String, payload: JSONObject): JSONObject {
        val data = payload.toString()
        val url = URL("https://${oauthHost(region)}/app/v2/ha/oauth/get_token?" + query("data" to data))
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 20_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.setRequestProperty("User-Agent", USER_AGENT)
            val status = connection.responseCode
            if (status == 401) throw RejectedRefresh()
            if (status != 200) throw OAuthException("authorization server answered $status")
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            if (json.optInt("code", -1) != 0) {
                val problem = json.optString("message") + " " + json.toString()
                if (problem.contains("96009") || problem.contains("70016") ||
                    problem.contains("refresh token", ignoreCase = true) ||
                    problem.contains("invalid token", ignoreCase = true)
                ) throw RejectedRefresh()
                throw OAuthException(json.optString("message", "token request failed"))
            }
            return json.optJSONObject("result") ?: throw OAuthException("token response has no result")
        } finally {
            connection.disconnect()
        }
    }

    private fun query(vararg pairs: Pair<String, String>): String =
        pairs.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
}
