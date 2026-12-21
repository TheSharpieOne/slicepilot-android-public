package world.yemyat.slicepilot.cloud

import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import world.yemyat.slicepilot.BuildConfig
import world.yemyat.slicepilot.cloud.auth.SecureTokenStore
import world.yemyat.slicepilot.repo.MakerworldApi
import java.io.IOException
import java.util.concurrent.TimeUnit
import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R

/**
 * Bambu Lab Cloud REST client: authentication, account profile / UID resolution,
 * and bound printer listing (`/v1/iot-service/api/user/bind`).
 *
 * Shares the persisted bearer token (`bambu_token`, `bambu_refresh_token`, `bambu_uid`)
 * in `slicer_prefs` with MakerWorld so signing in once covers both cloud printing
 * and MakerWorld model downloads.
 */
class BambuCloudClient(
    private val prefs: SharedPreferences,
    private val apiHostOverride: String? = null,
) {
    sealed class LoginResult {
        data class SignedIn(
            val accessToken: String,
            val refreshToken: String,
            val uid: String,
        ) : LoginResult()

        data class VerifyCodeRequired(
            val email: String,
            val message: String,
        ) : LoginResult()

        data class TfaRequired(
            val email: String,
            val tfaKey: String,
            val message: String,
        ) : LoginResult()

        data class CaptchaRequired(
            val message: String,
        ) : LoginResult()

        data class Error(
            val message: String,
        ) : LoginResult()
    }

    private val http by lazy {
        SharedHttpClient.base
            .newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    var region: String
        get() = prefs.getString(PREF_REGION, REGION_GLOBAL).orEmpty().ifBlank { REGION_GLOBAL }
        set(value) {
            val normalized = if (value.equals(REGION_CHINA, ignoreCase = true)) REGION_CHINA else REGION_GLOBAL
            prefs.edit().putString(PREF_REGION, normalized).apply()
        }

    val accessToken: String
        get() = SecureTokenStore.getString(prefs, PREF_TOKEN).orEmpty()

    val refreshToken: String
        get() = SecureTokenStore.getString(prefs, PREF_REFRESH_TOKEN).orEmpty()

    val uid: String
        get() = prefs.getString(PREF_UID, "").orEmpty()

    val email: String
        get() = prefs.getString(PREF_EMAIL, "").orEmpty()

    val displayName: String
        get() = prefs.getString(PREF_NAME, "").orEmpty()

    val isLoggedIn: Boolean
        get() = accessToken.isNotBlank()

    val apiHost: String
        get() = apiHostOverride?.trimEnd('/') ?: if (region == REGION_CHINA) API_HOST_CHINA else API_HOST_GLOBAL

    val webHost: String
        get() = if (region == REGION_CHINA) WEB_HOST_CHINA else WEB_HOST_GLOBAL

    val mqttHost: String
        get() = if (region == REGION_CHINA) MQTT_HOST_CHINA else MQTT_HOST_GLOBAL

    val signInPageUrl: String
        get() = if (region == REGION_CHINA) "$WEB_HOST_CHINA/zh-cn/sign-in" else "$WEB_HOST_GLOBAL/en/sign-in"

    fun bblHeaders(
        token: String = accessToken,
        userId: String = uid,
        includeContentType: Boolean = true,
    ): Map<String, String> =
        buildMap {
            if (token.isNotBlank()) put("Authorization", "Bearer $token")
            if (includeContentType) put("Content-Type", "application/json")
            put("Accept", "application/json")
            put("User-Agent", USER_AGENT)
            put("X-BBL-Client-Name", CLIENT_NAME)
            put("X-BBL-Client-Type", "slicer")
            put("X-BBL-Client-Version", CLIENT_VERSION)
            put("X-BBL-OS-Type", OS_TYPE)
            put("X-BBL-Agent-OS-Type", OS_TYPE)
            put("X-BBL-Language", "en-US")
            put("X-BBL-Executable-info", "{}")
            if (userId.isNotBlank()) {
                put("X-BBL-Client-ID", "slicer:$userId:sp00")
            }
        }

    fun adoptSession(
        accessToken: String,
        refreshToken: String = "",
        uid: String = "",
        email: String = "",
        name: String = "",
    ) {
        val cleanAccess = accessToken.trim()
        if (cleanAccess.isBlank()) return
        val resolvedUid = uid.trim().ifBlank { extractUidFromJwt(cleanAccess).orEmpty() }
        prefs
            .edit()
            .apply {
                SecureTokenStore.putString(this, PREF_TOKEN, cleanAccess)
                if (refreshToken.isNotBlank()) {
                    SecureTokenStore.putString(this, PREF_REFRESH_TOKEN, refreshToken.trim())
                }
                if (resolvedUid.isNotBlank()) putString(PREF_UID, resolvedUid)
                if (email.isNotBlank()) putString(PREF_EMAIL, email.trim())
                if (name.isNotBlank()) putString(PREF_NAME, name.trim())
            }.apply()
    }

    suspend fun login(
        email: String,
        password: String,
    ): LoginResult =
        withContext(Dispatchers.IO) {
            val cleanEmail = email.trim()
            if (cleanEmail.isBlank()) return@withContext LoginResult.Error(AppStrings.get(R.string.cl_bambu_enter_email))
            if (password.isBlank()) return@withContext LoginResult.Error(AppStrings.get(R.string.cl_enter_password))

            val attempts =
                buildList {
                    add(JSONObject().put("account", cleanEmail).put("password", password))
                    encryptPassword(password, BuildConfig.BAMBU_LOGIN_AES_KEY)?.let { enc ->
                        add(JSONObject().put("account", cleanEmail).put("password", enc).put("encrypted", true))
                    }
                    encryptPassword(password, BuildConfig.BAMBU_LOGIN_AES_KEY_ALT)?.let { enc ->
                        add(JSONObject().put("account", cleanEmail).put("password", enc).put("encrypted", true))
                    }
                }
            var lastError = AppStrings.get(R.string.cl_bambu_sign_in_failed)
            for (body in attempts) {
                when (val r = loginRequest(body, cleanEmail)) {
                    is LoginResult.SignedIn -> {
                        adoptSession(r.accessToken, r.refreshToken, r.uid, email = cleanEmail)
                        resolveUidAndProfile()
                        return@withContext r.copy(uid = uid)
                    }

                    is LoginResult.VerifyCodeRequired,
                    is LoginResult.TfaRequired,
                    is LoginResult.CaptchaRequired,
                    -> return@withContext r

                    is LoginResult.Error -> {
                        lastError = r.message
                        if (MakerworldApi.isNonRetryableLoginError(r.message)) {
                            return@withContext r
                        }
                    }
                }
            }
            LoginResult.Error(lastError)
        }

    suspend fun sendEmailVerificationCode(email: String): CloudResult<Unit> =
        withContext(Dispatchers.IO) {
            val cleanEmail = email.trim()
            if (cleanEmail.isBlank()) return@withContext CloudResult.Err(AppStrings.get(R.string.cl_enter_email))
            try {
                val payload = JSONObject().put("email", cleanEmail).put("type", "codeLogin").toString()
                val req =
                    Request
                        .Builder()
                        .url("$apiHost/v1/user-service/user/sendemail/code")
                        .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                        .header("User-Agent", USER_AGENT)
                        .header("Accept", "application/json")
                        .header("x-bbl-language", "en-US")
                        .header("x-bbl-region-global", (region != REGION_CHINA).toString())
                        .build()
                http.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (resp.code in 200..299) {
                        CloudResult.Ok(Unit)
                    } else {
                        val err = extractErrorMessage(text, AppStrings.get(R.string.cl_send_code_failed_http, resp.code))
                        CloudResult.Err(err)
                    }
                }
            } catch (e: Exception) {
                CloudResult.Err(e.message ?: AppStrings.get(R.string.cl_send_code_failed))
            }
        }

    suspend fun loginWithCode(
        email: String,
        code: String,
    ): LoginResult =
        withContext(Dispatchers.IO) {
            val cleanEmail = email.trim()
            val body = JSONObject().put("account", cleanEmail).put("code", code.trim())
            val result = loginRequest(body, cleanEmail)
            if (result is LoginResult.SignedIn) {
                adoptSession(result.accessToken, result.refreshToken, result.uid, email = cleanEmail)
                resolveUidAndProfile()
                return@withContext result.copy(uid = uid)
            }
            result
        }

    suspend fun loginWithTfa(
        email: String,
        tfaKey: String,
        tfaCode: String,
    ): LoginResult =
        withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject().put("tfaKey", tfaKey.trim()).put("tfaCode", tfaCode.trim()).toString()
                val req =
                    Request
                        .Builder()
                        .url("$webHost/api/sign-in/tfa")
                        .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                        .header("User-Agent", USER_AGENT)
                        .header("Accept", "application/json")
                        .build()
                http.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    val setCookies = resp.headers("Set-Cookie")
                    val cookieToken = MakerworldApi.extractCookieValue(setCookies, "token")
                    if (!cookieToken.isNullOrBlank()) {
                        val cookieRefresh = MakerworldApi.extractCookieValue(setCookies, "refreshToken").orEmpty()
                        adoptSession(cookieToken, cookieRefresh, email = email)
                        resolveUidAndProfile()
                        return@withContext LoginResult.SignedIn(cookieToken, cookieRefresh, uid)
                    }
                    val parsed = parseLoginResponse(resp.code, text, email)
                    if (parsed is LoginResult.SignedIn) {
                        adoptSession(parsed.accessToken, parsed.refreshToken, parsed.uid, email = email)
                        resolveUidAndProfile()
                        return@withContext parsed.copy(uid = uid)
                    }
                    parsed
                }
            } catch (e: Exception) {
                LoginResult.Error(e.message ?: AppStrings.get(R.string.cl_tfa_failed))
            }
        }

    private fun loginRequest(
        body: JSONObject,
        email: String,
    ): LoginResult =
        try {
            val req =
                Request
                    .Builder()
                    .url("$apiHost/v1/user-service/user/login")
                    .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .header("x-bbl-language", "en-US")
                    .header("x-bbl-region-global", (region != REGION_CHINA).toString())
                    .build()
            http.newCall(req).execute().use { resp ->
                parseLoginResponse(resp.code, resp.body?.string().orEmpty(), email, body.optBoolean("encrypted", false))
            }
        } catch (e: Exception) {
            LoginResult.Error(e.message ?: AppStrings.get(R.string.cl_bambu_sign_in_failed))
        }

    private fun parseLoginResponse(
        httpCode: Int,
        rawText: String,
        email: String,
        encryptedAttempt: Boolean = false,
    ): LoginResult =
        try {
            val session = MakerworldApi.parseBambuLoginResponse(httpCode, rawText, encryptedAttempt)
            LoginResult.SignedIn(session.accessToken, session.refreshToken, session.uid)
        } catch (e: MakerworldApi.BambuVerificationRequired) {
            LoginResult.VerifyCodeRequired(email, e.message ?: AppStrings.get(R.string.cl_sign_in_code_emailed))
        } catch (e: MakerworldApi.BambuTfaRequired) {
            LoginResult.TfaRequired(email, e.tfaKey, e.message ?: AppStrings.get(R.string.cl_enter_authenticator_code))
        } catch (e: MakerworldApi.BambuCaptchaRequired) {
            LoginResult.CaptchaRequired(e.message ?: AppStrings.get(R.string.cl_bambu_security_check_browser))
        } catch (e: IOException) {
            LoginResult.Error(e.message ?: AppStrings.get(R.string.cl_bambu_sign_in_failed))
        }

    /**
     * Resolves and caches the numeric Bambu user ID (`uid`) required for Cloud MQTT (`u_<uid>`)
     * as well as the user's display name and email.
     */
    suspend fun resolveUidAndProfile(): String =
        withContext(Dispatchers.IO) {
            val token = accessToken
            if (token.isBlank()) return@withContext ""
            var resolvedUid = uid.ifBlank { extractUidFromJwt(token).orEmpty() }
            if (resolvedUid.isNotBlank() && displayName.isNotBlank()) {
                prefs.edit().putString(PREF_UID, resolvedUid).apply()
                return@withContext resolvedUid
            }

            // 1. /v1/user-service/my/profile (returns uidStr, name, email)
            runCatching {
                val req =
                    Request
                        .Builder()
                        .url("$apiHost/v1/user-service/my/profile")
                        .get()
                        .apply { bblHeaders(token, resolvedUid, includeContentType = false).forEach { (k, v) -> header(k, v) } }
                        .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.code in 200..299) {
                        val json = JSONObject(resp.body?.string().orEmpty())
                        val u = json.optString("uidStr", "").ifBlank { json.optString("uid", "") }.trim()
                        val n = json.optString("name", "").ifBlank { json.optString("handle", "") }.trim()
                        val em = json.optString("email", "").ifBlank { json.optString("account", "") }.trim()
                        if (u.isNotBlank()) resolvedUid = u
                        prefs
                            .edit()
                            .apply {
                                if (resolvedUid.isNotBlank()) putString(PREF_UID, resolvedUid)
                                if (n.isNotBlank()) putString(PREF_NAME, n)
                                if (em.isNotBlank()) putString(PREF_EMAIL, em)
                            }.apply()
                    }
                }
            }

            // 2. Fallback: /v1/design-user-service/my/preference (always carries numeric uid)
            if (resolvedUid.isBlank()) {
                runCatching {
                    val req =
                        Request
                            .Builder()
                            .url("$apiHost/v1/design-user-service/my/preference")
                            .get()
                            .apply { bblHeaders(token, "", includeContentType = false).forEach { (k, v) -> header(k, v) } }
                            .build()
                    http.newCall(req).execute().use { resp ->
                        if (resp.code in 200..299) {
                            val json = JSONObject(resp.body?.string().orEmpty())
                            val u = json.optString("uid", "").trim().takeIf { it.isNotBlank() && it != "0" }.orEmpty()
                            val n = json.optString("name", "").ifBlank { json.optString("handle", "") }.trim()
                            if (u.isNotBlank()) resolvedUid = u
                            prefs
                                .edit()
                                .apply {
                                    if (resolvedUid.isNotBlank()) putString(PREF_UID, resolvedUid)
                                    if (n.isNotBlank() && displayName.isBlank()) putString(PREF_NAME, n)
                                }.apply()
                        }
                    }
                }
            }
            resolvedUid
        }

    /** Lists all printers bound to the signed-in Bambu Lab account (`GET /v1/iot-service/api/user/bind`). */
    suspend fun listPrinters(): CloudResult<List<CloudPrinter>> =
        withContext(Dispatchers.IO) {
            val token = accessToken
            if (token.isBlank()) return@withContext CloudResult.Err(AppStrings.get(R.string.cl_bambu_not_signed_in))
            try {
                val req =
                    Request
                        .Builder()
                        .url("$apiHost/v1/iot-service/api/user/bind")
                        .get()
                        .apply { bblHeaders(token, uid, includeContentType = false).forEach { (k, v) -> header(k, v) } }
                        .build()
                http.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (resp.code == 401) {
                        return@withContext CloudResult.Err(AUTH_EXPIRED_PREFIX + AppStrings.get(R.string.cl_bambu_session_expired))
                    }
                    if (resp.code == 403 && !text.contains("cloudflare", ignoreCase = true)) {
                        return@withContext CloudResult.Err(AUTH_EXPIRED_PREFIX + AppStrings.get(R.string.cl_bambu_session_rejected))
                    }
                    if (resp.code !in 200..299) {
                        return@withContext CloudResult.Err(
                            extractErrorMessage(text, AppStrings.get(R.string.cl_bambu_load_printers_failed_http, resp.code)),
                        )
                    }
                    val printers = parseBoundPrinters(text)
                    CloudResult.Ok(printers)
                }
            } catch (e: Exception) {
                Log.w(TAG, "listPrinters failed: ${e.message}")
                CloudResult.Err(e.message ?: AppStrings.get(R.string.cl_bambu_load_printers_failed))
            }
        }

    fun isAuthFailure(message: String): Boolean =
        message.startsWith(AUTH_EXPIRED_PREFIX) ||
            message.contains("unauthorized", ignoreCase = true) ||
            message.contains("token expired", ignoreCase = true) ||
            message.contains("invalid token", ignoreCase = true)

    suspend fun logout() {
        val token = accessToken
        prefs
            .edit()
            .apply {
                SecureTokenStore.putString(this, PREF_TOKEN, null)
                SecureTokenStore.putString(this, PREF_REFRESH_TOKEN, null)
                remove(PREF_UID)
                remove(PREF_NAME)
            }.apply()
        if (token.isNotBlank()) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val req =
                        Request
                            .Builder()
                            .url("$apiHost/v1/user-service/my/logout")
                            .post("""{"refreshtoken":""}""".toRequestBody(JSON_MEDIA_TYPE))
                            .apply { bblHeaders(token, "").forEach { (k, v) -> header(k, v) } }
                            .build()
                    http.newCall(req).execute().close()
                }
            }
        }
    }

    private fun encryptPassword(
        password: String,
        keyStr: String,
        ivStr: String = BuildConfig.BAMBU_LOGIN_AES_IV,
    ): String? {
        if (keyStr.isBlank() || ivStr.isBlank()) return null
        return runCatching {
            val key = javax.crypto.spec.SecretKeySpec(keyStr.toByteArray(Charsets.UTF_8), "AES")
            val iv = javax.crypto.spec.IvParameterSpec(ivStr.toByteArray(Charsets.UTF_8))
            val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS7Padding")
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key, iv)
            Base64.encodeToString(cipher.doFinal(password.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }.getOrNull()
    }

    companion object {
        private const val TAG = "BambuCloudClient"

        const val REGION_GLOBAL = "global"
        const val REGION_CHINA = "china"

        const val API_HOST_GLOBAL = "https://api.bambulab.com"
        const val API_HOST_CHINA = "https://api.bambulab.cn"
        const val WEB_HOST_GLOBAL = "https://bambulab.com"
        const val WEB_HOST_CHINA = "https://bambulab.cn"
        const val MQTT_HOST_GLOBAL = "us.mqtt.bambulab.com"
        const val MQTT_HOST_CHINA = "cn.mqtt.bambulab.com"
        const val MQTT_PORT = 8883

        const val CLIENT_NAME = "BambuStudio"
        const val CLIENT_VERSION = "02.08.01.55"
        const val OS_TYPE = "linux"
        const val USER_AGENT = "bambu_network_agent/$CLIENT_VERSION"

        internal const val PREF_TOKEN = "bambu_token"
        internal const val PREF_REFRESH_TOKEN = "bambu_refresh_token"
        internal const val PREF_UID = "bambu_uid"
        internal const val PREF_EMAIL = "bambu_cloud_email"
        internal const val PREF_NAME = "bambu_cloud_name"
        internal const val PREF_REGION = "bambu_cloud_region"

        internal const val AUTH_EXPIRED_PREFIX = "[BAMBU_AUTH] "
        internal val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /**
         * Decodes a Bambu JWT access token payload to extract the numeric user ID from
         * `"username": "u_<digits>"` (or `"uid"` / `"sub"`).
         */
        fun extractUidFromJwt(token: String): String? {
            val parts = token.trim().split('.')
            if (parts.size != 3) return null
            return runCatching {
                val payloadB64 = parts[1].replace('-', '+').replace('_', '/')
                val padded = payloadB64 + "=".repeat((4 - payloadB64.length % 4) % 4)
                val decoded = String(java.util.Base64.getDecoder().decode(padded), Charsets.UTF_8)
                val json = JSONObject(decoded)
                val rawUser =
                    json.optString("username", "")
                        .ifBlank { json.optString("uid", "") }
                        .ifBlank { json.optString("sub", "") }
                        .trim()
                rawUser.removePrefix("u_").takeIf { it.isNotBlank() && it.all(Char::isDigit) }
            }.getOrNull()
        }

        /**
         * Maps Bambu Lab internal hardware codes and product names to canonical profile-friendly
         * marketing names so [world.yemyat.slicepilot.model.PrinterProfileMatcher] selects the
         * exact bundled Bambu Lab OrcaSlicer profile automatically.
         */
        fun normalizeBambuModelName(
            productName: String,
            modelName: String,
        ): String {
            val prod = productName.trim()
            val code = modelName.trim().uppercase()
            val mapped =
                when {
                    code == "BL-P001" -> "Bambu Lab X1 Carbon"
                    code == "BL-P002" -> "Bambu Lab X1"
                    code == "C11" -> "Bambu Lab P1P"
                    code == "C12" -> "Bambu Lab P1S"
                    code == "C13" -> "Bambu Lab X1E"
                    code == "N1" -> "Bambu Lab A1 mini"
                    code == "N2S" -> "Bambu Lab A1"
                    code == "O1D" -> "Bambu Lab H2D"
                    code == "O1S" -> "Bambu Lab H2S"
                    code == "O1E" -> "Bambu Lab H2D Pro"
                    code == "O1C" || code == "O1C2" -> "Bambu Lab H2C"
                    code == "N6" -> "Bambu Lab X2D"
                    code == "N9" -> "Bambu Lab A2L"
                    code == "N7" || code == "P2S" -> "Bambu Lab P2S"
                    prod.isNotBlank() -> {
                        if (prod.startsWith("Bambu", ignoreCase = true)) prod else "Bambu Lab $prod"
                    }
                    modelName.isNotBlank() -> {
                        if (modelName.startsWith("Bambu", ignoreCase = true)) modelName.trim() else "Bambu Lab ${modelName.trim()}"
                    }
                    else -> "Bambu Lab"
                }
            return mapped
        }

        /** Parses `GET /v1/iot-service/api/user/bind` JSON into [CloudPrinter] entries. */
        fun parseBoundPrinters(rawJson: String): List<CloudPrinter> {
            val root =
                try {
                    JSONObject(rawJson)
                } catch (_: JSONException) {
                    throw IOException(AppStrings.get(R.string.cl_bambu_unexpected_response))
                }
            val code = if (root.isNull("code")) null else root.optInt("code", 0)
            val err = if (root.isNull("error")) "" else root.optString("error", "")
            val msg = if (root.isNull("message")) "" else root.optString("message", "")
            if (code != null && code != 0 && !msg.equals("success", ignoreCase = true)) {
                throw IOException(err.ifBlank { msg }.ifBlank { AppStrings.get(R.string.cl_bambu_cloud_error_code, code) })
            }
            val devices = root.optJSONArray("devices") ?: return emptyList()
            val out = ArrayList<CloudPrinter>(devices.length())
            for (i in 0 until devices.length()) {
                val d = devices.optJSONObject(i) ?: continue
                val devId = d.optString("dev_id", "").trim()
                if (devId.isBlank()) continue
                val productName = d.optString("dev_product_name", "").trim()
                val modelCode = d.optString("dev_model_name", "").trim()
                val model = normalizeBambuModelName(productName, modelCode)
                val name = d.optString("name", "").trim().ifBlank { model }
                val online = d.optBoolean("online", false)
                val accessCode = d.optString("dev_access_code", "").trim()
                val nozzle =
                    if (d.has("nozzle_diameter") && !d.isNull("nozzle_diameter")) {
                        d.optDouble("nozzle_diameter", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }?.toFloat()
                    } else {
                        null
                    }
                out.add(
                    CloudPrinter(
                        id = devId,
                        name = name,
                        model = model,
                        online = online,
                        provider = CloudProvider.BAMBU,
                        nozzleDiameter = nozzle,
                        accessCode = accessCode,
                        modelCode = modelCode,
                    ),
                )
            }
            return out
        }

        internal fun extractErrorMessage(
            raw: String,
            fallback: String,
        ): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return fallback
            return runCatching {
                val j = JSONObject(trimmed)
                j.optString("message", "")
                    .ifBlank { j.optString("error", "") }
                    .ifBlank { j.optString("msg", "") }
                    .takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                    ?: fallback
            }.getOrDefault(fallback)
        }
    }
}
