package world.yemyat.slicepilot.cloud.auth

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class CloudAuthClient(
    context: Context,
) {
    private val prefs: SharedPreferences =
        (context.applicationContext ?: context).getSharedPreferences("elegoo_cloud", Context.MODE_PRIVATE)

    var region: String
        get() = prefs.getString("region", "global") ?: "global"
        set(v) = prefs.edit().putString("region", v).apply()

    private val gateway: String
        get() =
            if (region == "china") {
                BuildConfig.CLOUD_GATEWAY_CHINA
            } else {
                BuildConfig.CLOUD_GATEWAY_GLOBAL
            }

    private val accountApi = "/api/v1/account-center-server"
    private val clientId = BuildConfig.CLOUD_CLIENT_ID

    private companion object {
        val FALLBACK_PUBLIC_KEY = BuildConfig.CLOUD_RSA_PUBLIC_KEY
    }

    val loginPageUrl: String
        get() =
            if (region == "china") {
                BuildConfig.CLOUD_LOGIN_URL_CHINA
            } else {
                BuildConfig.CLOUD_LOGIN_URL_GLOBAL
            }

    val isLoggedIn: Boolean get() = !accessToken.isNullOrBlank()

    var sessionCookie: String?
        get() = SecureTokenStore.getString(prefs, "session_cookie")
        set(v) = SecureTokenStore.putString(prefs, "session_cookie", v)

    var accessToken: String?
        get() = SecureTokenStore.getString(prefs, "access_token")
        private set(v) = SecureTokenStore.putString(prefs, "access_token", v)

    var refreshToken: String?
        get() = SecureTokenStore.getString(prefs, "refresh_token")
        private set(v) = SecureTokenStore.putString(prefs, "refresh_token", v)

    var userId: String
        get() = prefs.getString("user_id", "") ?: ""
        set(v) = prefs.edit().putString("user_id", v).apply()

    var nickname: String
        get() = prefs.getString("nickname", "") ?: ""
        private set(v) = prefs.edit().putString("nickname", v).apply()

    var email: String
        get() = prefs.getString("email", "") ?: ""
        private set(v) = prefs.edit().putString("email", v).apply()

    private var accessTokenExpire: Long
        get() = prefs.getLong("access_token_expire", 0L)
        set(v) = prefs.edit().putLong("access_token_expire", v).apply()

    fun saveSession(
        token: String,
        refresh: String?,
        nick: String,
        mail: String,
    ) {
        accessToken = token
        refreshToken = refresh
        nickname = nick
        email = mail
    }

    fun logout() {
        prefs.edit().clear().apply()
    }

    fun tokenUsable(): Boolean = accessTokenExpire == 0L || System.currentTimeMillis() < accessTokenExpire - 60_000L

    suspend fun refreshIfNeeded(): Boolean = tokenUsable() || refreshTokens()

    /** Maps raw Elegoo cloud login errors to user-friendly text. */
    private fun friendlyLoginError(
        msg: String,
        code: Int,
        nextSendSeconds: Int? = null,
    ): String {
        CloudEmailCodeLogin.friendlyError(msg, code, nextSendSeconds)?.let { return it }
        return when {
            msg.contains("password error", ignoreCase = true) -> {
                "Wrong email or password. Please try again."
            }

            msg.contains("user not exist", ignoreCase = true) -> {
                "No account found for this email. Please sign up first."
            }

            msg.contains("账号锁定") || msg.contains("locked", ignoreCase = true) -> {
                "Account temporarily locked after too many attempts. Wait a few minutes and try again."
            }

            // "访问令牌不存在" — a provider token that was already spent, or never issued.
            msg.contains("访问令牌") -> {
                "That sign-in link didn't work. Please try signing in again."
            }

            msg.isBlank() -> {
                "Login failed (code $code)"
            }

            else -> {
                msg
            }
        }
    }

    /**
     * Requests a 6-digit login verification code to be emailed to [emailAddr].
     * Returns the cooldown in seconds before another code may be requested.
     */
    suspend fun sendEmailLoginCode(emailAddr: String): CloudAuthResult<Int> =
        withContext(Dispatchers.IO) {
            val email = CloudEmailCodeLogin.normalizeEmail(emailAddr)
            if (!CloudEmailCodeLogin.isValidEmail(email)) {
                return@withContext CloudAuthResult.Err("Please enter a valid email address.")
            }
            try {
                val resp =
                    apiPost(
                        accountApi + CloudEmailCodeLogin.SEND_CODE_PATH,
                        CloudEmailCodeLogin.sendCodeBody(email, clientId),
                        authed = false,
                    )
                if (!isSuccess(resp)) {
                    val nextSend = CloudEmailCodeLogin.nextSendTimeSeconds(resp)
                    return@withContext CloudAuthResult.Err(
                        friendlyLoginError(
                            resp.optString("msg", ""),
                            resp.optInt("code"),
                            nextSend,
                        ),
                    )
                }
                val cooldown =
                    CloudEmailCodeLogin.nextSendTimeSeconds(resp)
                        ?: CloudEmailCodeLogin.DEFAULT_COOLDOWN_SECONDS
                CloudAuthResult.Ok(cooldown)
            } catch (e: Exception) {
                CloudAuthResult.Err(e.message ?: "Failed to send verification code")
            }
        }

    /** Signs in with an email address and the 6-digit code sent by [sendEmailLoginCode]. */
    suspend fun loginWithEmailCode(
        emailAddr: String,
        verificationCode: String,
    ): CloudAuthResult<CloudLoginData> =
        withContext(Dispatchers.IO) {
            val email = CloudEmailCodeLogin.normalizeEmail(emailAddr)
            val code = CloudEmailCodeLogin.sanitizeCode(verificationCode)
            if (!CloudEmailCodeLogin.isValidEmail(email)) {
                return@withContext CloudAuthResult.Err("Please enter a valid email address.")
            }
            if (!CloudEmailCodeLogin.isCompleteCode(code)) {
                return@withContext CloudAuthResult.Err(
                    "Please enter the ${CloudEmailCodeLogin.CODE_LENGTH}-digit verification code.",
                )
            }
            try {
                val resp =
                    apiPost(
                        accountApi + CloudEmailCodeLogin.LOGIN_PATH,
                        CloudEmailCodeLogin.loginBody(email, code, clientId),
                        authed = false,
                    )
                if (!isSuccess(resp)) {
                    return@withContext CloudAuthResult.Err(
                        friendlyLoginError(resp.optString("msg", ""), resp.optInt("code")),
                    )
                }
                val data =
                    CloudLoginData.from(resp)
                        ?: return@withContext CloudAuthResult.Err("login: no accessToken in response")
                storeLoginData(data, emailIfBlank = email, nicknameIfBlank = email.substringBefore('@'))
                CloudAuthResult.Ok(data)
            } catch (e: Exception) {
                CloudAuthResult.Err(e.message ?: "login failed")
            }
        }

    suspend fun login(
        emailAddr: String,
        password: String,
    ): CloudAuthResult<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val pubKeyPem = fetchPublicKeyOrFallback()
                val publicKey = parseRsaPublicKey(pubKeyPem)

                val rnd = SecureRandom()
                val keyBytes = ByteArray(32).also { rnd.nextBytes(it) }
                val ivBytes = ByteArray(16).also { rnd.nextBytes(it) }

                val aes = Cipher.getInstance("AES/CBC/PKCS5Padding")
                aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
                val encEmail =
                    Base64.encodeToString(
                        aes.doFinal(emailAddr.toByteArray(Charsets.UTF_8)),
                        Base64.NO_WRAP,
                    )
                val encPwd =
                    Base64.encodeToString(
                        aes.doFinal(password.toByteArray(Charsets.UTF_8)),
                        Base64.NO_WRAP,
                    )

                val rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding")
                rsa.init(Cipher.ENCRYPT_MODE, publicKey)
                val aesKeyB64 = Base64.encodeToString(rsa.doFinal(keyBytes), Base64.NO_WRAP)
                val aesIvB64 = Base64.encodeToString(rsa.doFinal(ivBytes), Base64.NO_WRAP)

                val body =
                    JSONObject()
                        .put("clientId", clientId)
                        .put("email", emailAddr)
                        .put("encryptEmail", encEmail)
                        .put("password", encPwd)
                        .put("aesIv", aesIvB64)
                        .put("aesKey", aesKeyB64)
                        .put("reEncode", true)

                val resp =
                    apiPost(
                        accountApi + "/account-auth/login/email/password",
                        body,
                        authed = false,
                    )
                if (!isSuccess(resp)) {
                    return@withContext CloudAuthResult.Err(
                        friendlyLoginError(
                            resp.optString("msg", ""),
                            resp.optInt("code"),
                        ),
                    )
                }
                val data =
                    CloudLoginData.from(resp)
                        ?: return@withContext CloudAuthResult.Err("login: no accessToken in response")
                storeLoginData(data, emailIfBlank = emailAddr, nicknameIfBlank = emailAddr.substringBefore('@'))
                CloudAuthResult.Ok(Unit)
            } catch (e: Exception) {
                CloudAuthResult.Err(e.message ?: "login failed")
            }
        }

    /**
     * Google sign-in (and Facebook) is wired up for the international region only: the China
     * gateway has no provider configured, so the button would open a page that cannot finish.
     */
    val socialSignInSupported: Boolean
        get() = region != "china"

    /**
     * The address to open in a browser tab ([androidx.browser.customtabs.CustomTabsIntent]) to start
     * a social sign-in. Elegoo's own Google client runs the OAuth dance server side, so the app needs
     * no Google OAuth client of its own — see [CloudSocialLogin].
     */
    fun socialSignInUrl(provider: String = CloudSocialLogin.PROVIDER_GOOGLE): String =
        CloudSocialLogin.redirectUrl(gateway + accountApi, clientId, provider)

    /** Trades the one-shot provider token off the callback for a session, the way [login] does for a password. */
    suspend fun loginWithSocial(
        provider: String,
        providerToken: String,
    ): CloudAuthResult<CloudLoginData> =
        withContext(Dispatchers.IO) {
            val name = CloudSocialLogin.normalizeProvider(provider)
            if (!CloudSocialLogin.isSupported(provider)) {
                return@withContext CloudAuthResult.Err("Unsupported sign-in provider: $provider")
            }
            try {
                val resp =
                    apiPost(
                        accountApi + CloudSocialLogin.TOKEN_PATH,
                        JSONObject().put("token", providerToken).put("clientId", clientId),
                        authed = false,
                    )
                if (!isSuccess(resp)) {
                    return@withContext CloudAuthResult.Err(
                        friendlyLoginError(resp.optString("msg", ""), resp.optInt("code")),
                    )
                }
                val data =
                    CloudLoginData.from(resp)
                        ?: return@withContext CloudAuthResult.Err("$name: no token in response")
                storeLoginData(data)
                CloudAuthResult.Ok(data)
            } catch (e: Exception) {
                CloudAuthResult.Err(e.message ?: "$name login failed")
            }
        }

    /** One place where a login answer becomes stored state; the paths differ only by what they know. */
    private fun storeLoginData(
        data: CloudLoginData,
        emailIfBlank: String = "",
        nicknameIfBlank: String = "",
    ) {
        accessToken = data.token
        refreshToken = data.refreshToken.ifBlank { null }
        accessTokenExpire = data.accessTokenExpireTime
        email = data.email.ifBlank { emailIfBlank }.ifBlank { email }
        nickname = data.nickname.ifBlank { nicknameIfBlank }.ifBlank { nickname }
    }

    private val refreshMutex = Mutex()

    suspend fun refreshTokens(): Boolean =
        withContext(Dispatchers.IO) {
            refreshMutex.withLock {
                if (tokenUsable()) return@withLock true
                val rt = refreshToken ?: return@withLock false
                try {
                    val resp =
                        apiPost(
                            accountApi + "/account-auth/token/refresh",
                            JSONObject().put("refreshToken", rt).put("clientId", clientId),
                            authed = false,
                        )
                    if (!isSuccess(resp)) return@withLock false
                    val data = resp.optJSONObject("data") ?: return@withLock false
                    val token = data.optString("accessToken", "")
                    if (token.isBlank()) return@withLock false
                    accessToken = token
                    data.optString("refreshToken").takeIf { it.isNotBlank() }?.let { refreshToken = it }
                    accessTokenExpire = data.optLong("accessTokenExpireTime", 0L)
                    true
                } catch (e: Exception) {
                    false
                }
            }
        }

    suspend fun checkSession(): CloudAuthResult<CloudAuthUser> =
        withContext(Dispatchers.IO) {
            if (accessToken.isNullOrBlank()) {
                return@withContext CloudAuthResult.Err("not logged in")
            }
            if (!tokenUsable() && !refreshTokens()) {
                return@withContext CloudAuthResult.Err("session expired")
            }
            CloudAuthResult.Ok(CloudAuthUser(nickname, email, region))
        }

    fun isAuthFailure(message: String): Boolean {
        val m = message.lowercase()
        return m.contains("http 401") ||
            m.contains("http 403") ||
            m.contains("code 401") ||
            m.contains("code 403") ||
            m.contains("unauthorized") ||
            m.contains("session expired") ||
            m.contains("token invalid") ||
            m.contains("invalid token") ||
            m.contains("not logged in") ||
            // The Elegoo cloud (China region) answers with Chinese messages, e.g.
            // "账号未登录" when the session was dropped (one login per account).
            m.contains("未登录") ||
            m.contains("登录失效") ||
            m.contains("登录已失效") ||
            m.contains("登录已过期") ||
            m.contains("登录状态已失效") ||
            m.contains("登录超时") ||
            m.contains("请重新登录") ||
            m.contains("身份验证失败")
    }

    fun captureWebViewCookie(): String =
        try {
            val cm = android.webkit.CookieManager.getInstance()
            cm.flush()
            val domains = BuildConfig.CLOUD_COOKIE_DOMAINS.split(",")
            val merged = LinkedHashMap<String, String>()
            for (d in domains) {
                val c = cm.getCookie(d) ?: continue
                for (part in c.split(";")) {
                    val p = part.trim()
                    val name = p.substringBefore("=")
                    if (name.isNotEmpty()) merged[name] = p
                }
            }
            merged.values.joinToString("; ")
        } catch (e: Exception) {
            ""
        }

    private suspend fun fetchPublicKeyOrFallback(): String {
        return try {
            val keyJson =
                apiPost(
                    accountApi + "/account-auth/key",
                    JSONObject().put("clientId", clientId),
                    authed = false,
                )
            if (isSuccess(keyJson)) {
                extractPublicKey(keyJson)?.let { return it }
            }
            FALLBACK_PUBLIC_KEY
        } catch (e: Exception) {
            FALLBACK_PUBLIC_KEY
        }
    }

    private suspend fun apiPost(
        path: String,
        body: JSONObject,
        authed: Boolean,
    ): JSONObject = postRaw(gateway + path, body, authed)

    private fun isSuccess(json: JSONObject): Boolean {
        val code = json.optInt("code", 200)
        return code == 200 || code == 0
    }

    private fun extractPublicKey(json: JSONObject): String? {
        return when (val d = json.opt("data")) {
            is JSONObject -> {
                for (k in listOf("publicKey", "key", "rsaPublicKey", "public_key")) {
                    val v = d.optString(k, "")
                    if (v.isNotBlank()) return v
                }
                null
            }

            is String -> {
                d.takeIf { it.isNotBlank() }
            }

            else -> {
                null
            }
        }
    }

    private fun parseRsaPublicKey(pem: String): java.security.PublicKey {
        val body =
            pem
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replace("-----BEGIN RSA PUBLIC KEY-----", "")
                .replace("\\s".toRegex(), "")
        val der = Base64.decode(body, Base64.DEFAULT)
        return try {
            KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
        } catch (e: Exception) {
            try {
                KeyFactory.getInstance("RSA").generatePublic(spkiFromPkcs1(der))
            } catch (e2: Exception) {
                KeyFactory.getInstance("RSA").generatePublic(PKCS8EncodedKeySpec(der))
            }
        }
    }

    private fun spkiFromPkcs1(pkcs1: ByteArray): X509EncodedKeySpec {
        val algorithmId =
            byteArrayOf(
                0x30,
                0x0d,
                0x06,
                0x09,
                0x2a,
                0x86.toByte(),
                0x48,
                0x86.toByte(),
                0xf7.toByte(),
                0x0d,
                0x01,
                0x01,
                0x01,
                0x05,
                0x00,
            )
        val bitString = derWrap(0x03, byteArrayOf(0x00) + pkcs1)
        val seqBody = algorithmId + bitString
        return X509EncodedKeySpec(derWrap(0x30, seqBody))
    }

    private fun derWrap(
        tag: Int,
        body: ByteArray,
    ): ByteArray {
        val len = body.size
        val lenBytes: ByteArray =
            when {
                len < 128 -> byteArrayOf(len.toByte())
                len < 256 -> byteArrayOf(0x81.toByte(), len.toByte())
                len < 65536 -> byteArrayOf(0x82.toByte(), (len shr 8).toByte(), len.toByte())
                else -> byteArrayOf(0x83.toByte(), (len shr 16).toByte(), (len shr 8).toByte(), len.toByte())
            }
        return byteArrayOf(tag.toByte()) + lenBytes + body
    }

    private fun baseHeaders(authed: Boolean): Map<String, String> {
        val h = HashMap<String, String>()
        h["Accept"] = "application/json"
        h["User-Lang"] = "en"
        h["X-Client-Request-Id"] =
            java.util.UUID
                .randomUUID()
                .toString()
        h["User-Agent"] =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        if (authed) {
            accessToken?.let { h["Authorization"] = "Bearer $it" }
        }
        sessionCookie?.let { if (it.isNotBlank()) h["Cookie"] = it }
        return h
    }

    private fun applyTls(conn: HttpURLConnection) {
        if (conn is javax.net.ssl.HttpsURLConnection) {
            try {
                val ctx =
                    javax.net.ssl.SSLContext
                        .getInstance("TLSv1.2")
                ctx.init(null, null, SecureRandom())
                conn.sslSocketFactory = ctx.socketFactory
            } catch (e: Exception) {
                android.util.Log.w("CloudAuthClient", "TLS 1.2 setup failed", e)
            }
        }
    }

    private fun postRaw(
        url: String,
        body: JSONObject,
        authed: Boolean,
    ): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        baseHeaders(authed).forEach { (k, v) -> conn.setRequestProperty(k, v) }
        applyTls(conn)
        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
        } catch (e: Exception) {
            android.util.Log.e("CloudAuthClient", "POST write failed: $url", e)
            throw e
        }
        return readJson(conn)
    }

    private fun readJson(conn: HttpURLConnection): JSONObject {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text =
            stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).useLines { ls -> ls.joinToString("") }
            } ?: ""
        if (code !in 200..299) {
            throw RuntimeException("HTTP $code: ${text.take(200)}")
        }
        return if (text.isNotBlank()) JSONObject(text) else JSONObject()
    }
}
