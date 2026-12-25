package com.tyco.fapiao_box.service

import com.tyco.fapiao_box.BuildConfig
import com.tyco.fapiao_box.data.TokenStore
import com.tyco.fapiao_box.model.UserState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class AuthException(val code: String, override val message: String, val statusCode: Int? = null) : Exception(message) {
    val needsPasswordChange: Boolean get() = code == "FORBIDDEN_MUST_CHANGE_PASSWORD"
    val sessionExpired: Boolean get() = code == "REFRESH_INVALID" || code == "UNAUTHORIZED" || code == "TOKEN_INVALID"
}

class NetworkUnavailableException : Exception("网络异常，请稍后重试")

class ApiNotConfiguredException : Exception("API_BASE_URL 未配置：请使用 -PapiBaseUrl=... 构建后再使用账号与云端功能。")

data class CaptchaChallenge(val challenge: String, val difficulty: Int, val expiresIn: Int)

data class ActivationResult(val user: UserState, val duration: String?, val expiresAt: String?)

enum class RefreshOutcome { success, invalid, transient }

/** 统计 SHA-256 摘要十六进制表示的前导 0 个数（每字节 2 个 nibble）。 */
internal fun captchaLeadingZeroNibbles(hash: ByteArray): Int {
    var zeros = 0
    for (b in hash) {
        if (b == 0.toByte()) {
            zeros += 2
            continue
        }
        if (((b.toInt() shr 4) and 0xF) == 0) zeros += 1
        break
    }
    return zeros
}

/** 9 个用户端点的封装：兼容 Flutter 版路径、错误结构与刷新语义。 */
class ApiClient(private val tokenStore: TokenStore) {
    private val baseUrl: String = BuildConfig.API_BASE_URL.trim().trimEnd('/')
    val isConfigured: Boolean get() = baseUrl.isNotEmpty()
    var onUserRefreshed: ((UserState) -> Unit)? = null

    private fun ensureConfigured() { if (!isConfigured) throw ApiNotConfiguredException() }

    private class HttpFailure(val status: Int, val body: String) : Exception("HTTP $status")

    private fun sendRaw(method: String, url: String, body: JSONObject?, token: String?): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 10000
        conn.readTimeout = 15000
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Accept", "application/json")
        if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
        if (body != null && method != "GET") {
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            code to text
        } catch (e: Exception) {
            throw NetworkUnavailableException()
        } finally {
            conn.disconnect()
        }
    }

    /** 原始字节请求：用于下载邮件 .eml 原文 / 空体 POST ack，不做 JSON 包装。 */
    private fun sendRawBytes(method: String, url: String, token: String?, isPost: Boolean): Pair<Int, ByteArray> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 10000
        conn.readTimeout = 30000
        if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("Accept", "message/rfc822, application/json")
        if (isPost) {
            // POST ack 无请求体：显式定长 0，避免 HttpURLConnection 退化为 chunked 或转 GET
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            conn.setFixedLengthStreamingMode(0)
            conn.outputStream.use { /* 空体 */ }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            code to bytes
        } catch (e: Exception) {
            throw NetworkUnavailableException()
        } finally {
            conn.disconnect()
        }
    }

    /** 带登录态与 401 刷新重试的字节请求。 */
    private fun requestBytes(method: String, path: String, isPost: Boolean = false): ByteArray {
        ensureConfigured()
        val url = baseUrl + path
        val token = tokenStore.accessToken
        val (status, bytes) = sendRawBytes(method, url, token, isPost)
        if (status in 200..299) return bytes
        if (status == 401) {
            val firstErr = parseError(status, String(bytes, Charsets.UTF_8))
            if (firstErr.code == "WRONG_PASSWORD" || firstErr.code == "WRONG_OLD_PASSWORD") throw firstErr
            when (refreshSingleFlight(token)) {
                RefreshOutcome.invalid -> throw AuthException("REFRESH_INVALID", "登录状态已失效，请重新登录")
                RefreshOutcome.transient -> throw NetworkUnavailableException()
                RefreshOutcome.success -> {
                    val (status2, bytes2) = sendRawBytes(method, url, tokenStore.accessToken, isPost)
                    if (status2 in 200..299) return bytes2
                    throw parseError(status2, String(bytes2, Charsets.UTF_8))
                }
            }
        }
        throw parseError(status, String(bytes, Charsets.UTF_8))
    }

    private fun parseError(status: Int, text: String): AuthException {
        try {
            val o = JSONObject(text)
            val err = o.optJSONObject("error")
            if (err != null) return AuthException(err.optString("code", "UNKNOWN"), err.optString("message", "请求失败"), status)
        } catch (_: Exception) {}
        if (status == 401) return AuthException("UNAUTHORIZED", "登录状态已失效", 401)
        if (status >= 500) return AuthException("NETWORK_ERROR", "服务器暂时不可用（HTTP $status），请稍后重试", status)
        return AuthException("NETWORK_ERROR", "请求失败（HTTP $status），请检查网络或稍后重试", status)
    }

    private fun request(method: String, path: String, body: JSONObject? = null, auth: Boolean = true): JSONObject? {
        ensureConfigured()
        val url = baseUrl + path
        val token = if (auth) tokenStore.accessToken else null
        val (status, text) = sendRaw(method, url, body, token)
        if (status in 200..299) {
            if (status == 204 || text.isBlank()) return null
            return try { JSONObject(text) } catch (_: Exception) { null }
        }
        if (status == 401 && auth && !path.startsWith("/auth/")) {
            val firstErr = parseError(status, text)
            if (firstErr.code == "WRONG_PASSWORD" || firstErr.code == "WRONG_OLD_PASSWORD") throw firstErr
            when (refreshSingleFlight(token)) {
                RefreshOutcome.invalid -> throw AuthException("REFRESH_INVALID", "登录状态已失效，请重新登录")
                RefreshOutcome.transient -> throw NetworkUnavailableException()
                RefreshOutcome.success -> {
                    val newToken = tokenStore.accessToken
                    val (status2, text2) = sendRaw(method, url, body, newToken)
                    if (status2 in 200..299) return if (status2 == 204 || text2.isBlank()) null else try { JSONObject(text2) } catch (_: Exception) { null }
                    throw parseError(status2, text2)
                }
            }
        }
        throw parseError(status, text)
    }

    private val refreshLock = Any()
    @Volatile private var refreshing: Boolean = false

    private fun refreshSingleFlight(tokenUsed: String?): RefreshOutcome {
        synchronized(refreshLock) {
            // 简单串行：如果其他线程已刷新出新的 token，直接复用
            val session = tokenStore.readSession()
            if (tokenUsed != null && session?.accessToken != null && session.accessToken != tokenUsed) return RefreshOutcome.success
            return doRefresh(tokenUsed)
        }
    }

    private fun doRefresh(tokenUsed: String?): RefreshOutcome {
        if (!isConfigured) return RefreshOutcome.transient
        return try {
            tokenStore.runExclusive {
                val session = tokenStore.readSession()
                val refreshToken = session?.refreshToken
                if (refreshToken.isNullOrEmpty()) return@runExclusive RefreshOutcome.invalid
                if (tokenUsed != null && session.accessToken != null && session.accessToken != tokenUsed) return@runExclusive RefreshOutcome.success
                val (status, text) = try {
                    sendRaw("POST", "$baseUrl/auth/refresh", JSONObject().put("refreshToken", refreshToken), null)
                } catch (_: Exception) { return@runExclusive RefreshOutcome.transient }
                if (status == 401) {
                    try {
                        val o = JSONObject(text); val err = o.optJSONObject("error")
                        if (err?.optString("code") == "REFRESH_INVALID") return@runExclusive RefreshOutcome.invalid
                    } catch (_: Exception) {}
                    return@runExclusive RefreshOutcome.transient
                }
                if (status !in 200..299) return@runExclusive RefreshOutcome.transient
                try {
                    val o = JSONObject(text)
                    val access = o.optString("accessToken")
                    val refresh = o.optString("refreshToken")
                    val userObj = o.optJSONObject("user")
                    if (access.isEmpty() || refresh.isEmpty() || userObj == null) return@runExclusive RefreshOutcome.transient
                    val user = UserState.fromJson(userObj)
                    tokenStore.saveSession(access, refresh, user)
                    onUserRefreshed?.invoke(user)
                    RefreshOutcome.success
                } catch (_: Exception) { RefreshOutcome.transient }
            }
        } catch (_: Exception) { RefreshOutcome.transient }
    }

    // ---------- 9 个端点 ----------

    fun fetchCaptcha(): CaptchaChallenge {
        val o = request("GET", "/auth/captcha", auth = false) ?: throw AuthException("UNKNOWN", "请求失败")
        return CaptchaChallenge(o.optString("challenge"), o.optInt("difficulty", 5), o.optInt("expiresIn", 300))
    }

    fun login(email: String, password: String, challenge: String? = null, nonce: String? = null): Triple<String, String, UserState> {
        val body = JSONObject().put("email", email).put("password", password)
        if (challenge != null && nonce != null) {
            body.put("captcha", JSONObject().put("challenge", challenge).put("nonce", nonce))
        }
        val o = request("POST", "/auth/login", body, auth = false) ?: throw AuthException("UNKNOWN", "请求失败")
        return Triple(o.getString("accessToken"), o.getString("refreshToken"), UserState.fromJson(o.getJSONObject("user")))
    }

    fun register(email: String, password: String, nickname: String?, challenge: String, nonce: String): Triple<String, String, UserState> {
        val body = JSONObject().put("email", email).put("password", password)
            .put("captcha", JSONObject().put("challenge", challenge).put("nonce", nonce))
        if (!nickname.isNullOrEmpty()) body.put("nickname", nickname)
        val o = request("POST", "/auth/register", body, auth = false) ?: throw AuthException("UNKNOWN", "请求失败")
        return Triple(o.getString("accessToken"), o.getString("refreshToken"), UserState.fromJson(o.getJSONObject("user")))
    }

    fun logout() {
        try {
            val refresh = tokenStore.refreshToken
            request("POST", "/auth/logout", JSONObject().put("refreshToken", refresh ?: JSONObject.NULL), auth = false)
        } catch (_: AuthException) {}
        catch (_: Exception) {}
    }

    fun me(): UserState {
        val o = request("GET", "/me") ?: throw AuthException("UNKNOWN", "请求失败")
        return UserState.fromJson(o)
    }

    fun changePassword(oldPassword: String?, newPassword: String): UserState {
        val refresh = tokenStore.refreshToken
        val body = JSONObject().put("newPassword", newPassword)
        if (oldPassword != null) body.put("oldPassword", oldPassword)
        if (refresh != null) body.put("refreshToken", refresh)
        val o = request("POST", "/me/password", body) ?: throw AuthException("UNKNOWN", "请求失败")
        val user = UserState.fromJson(o.getJSONObject("user"))
        // 后端改密会递增 token_version 使旧 accessToken 立即失效并下发新令牌；原子写入新会话，避免下一次请求先吃一次 401
        val newAccess = o.optString("accessToken")
        val newRefresh = o.optString("refreshToken").ifEmpty { refresh.orEmpty() }
        if (newAccess.isNotEmpty() && newRefresh.isNotEmpty()) {
            tokenStore.saveSession(newAccess, newRefresh, user)
            onUserRefreshed?.invoke(user)
        }
        return user
    }

    fun activate(code: String): ActivationResult {
        val o = request("POST", "/me/activate", JSONObject().put("code", code.uppercase())) ?: throw AuthException("UNKNOWN", "请求失败")
        val a = o.optJSONObject("activation")
        return ActivationResult(UserState.fromJson(o.getJSONObject("user")), a?.optString("duration"), a?.optString("expiresAt"))
    }

    fun setCustomMailPrefix(prefix: String): UserState {
        val o = request("POST", "/me/mail-prefix", JSONObject().put("prefix", prefix)) ?: throw AuthException("UNKNOWN", "请求失败")
        return UserState.fromJson(o.getJSONObject("user"))
    }

    fun resetCustomMailPrefix(): UserState {
        val o = request("DELETE", "/me/mail-prefix") ?: throw AuthException("UNKNOWN", "请求失败")
        return UserState.fromJson(o.getJSONObject("user"))
    }

    fun deleteAccount(password: String) {
        request("DELETE", "/me", JSONObject().put("password", password))
    }

    // ---------- 邮件（云端暂存，App 经 HTTPS 拉取） ----------

    /** 最近 5000 封暂存邮件 id（升序）。 */
    fun listMailIds(): List<Long> {
        val o = request("GET", "/me/mail/ids") ?: throw AuthException("UNKNOWN", "请求失败")
        val arr = o.optJSONArray("ids") ?: return emptyList()
        val out = ArrayList<Long>(arr.length())
        for (i in 0 until arr.length()) {
            val v = arr.optLong(i, 0L)
            if (v > 0) out.add(v)
        }
        return out
    }

    /** 下载一封暂存邮件的 .eml 原文。 */
    fun fetchMailRaw(id: Long): ByteArray = requestBytes("GET", "/me/mail/messages/$id/raw")

    /** 确认已收取（幂等，空体 POST，服务端返回 204）。 */
    fun ackMail(id: Long) {
        requestBytes("POST", "/me/mail/messages/$id/ack", isPost = true)
    }
}

/** 会话状态与登录门禁。 */
class AuthService(private val tokenStore: TokenStore, val api: ApiClient) {
    private val _user = MutableStateFlow<UserState?>(null)
    val user: StateFlow<UserState?> = _user
    var restored: Boolean = false
        private set

    init { api.onUserRefreshed = { u -> if (_user.value != null) _user.value = u } }

    suspend fun restoreLocal() = withContext(Dispatchers.IO) {
        val session = try { tokenStore.readSession() } catch (_: Exception) { null }
        if (session != null) {
            if (session.user != null) _user.value = session.user
            else if (session.hasRefreshToken) {
                try { api.me().let { fresh -> if (tokenStore.readSession()?.hasRefreshToken == true) { _user.value = fresh; tokenStore.updateUser(fresh) } } } catch (_: Exception) {}
            }
        }
        restored = true
    }

    fun currentUser(): UserState? = _user.value
    val isAuthenticated: Boolean get() = _user.value != null
    val isPaid: Boolean get() = _user.value?.isPaid == true

    private suspend fun saveSession(access: String, refresh: String, user: UserState) = withContext(Dispatchers.IO) {
        tokenStore.saveSession(access, refresh, user)
        _user.value = user
    }

    suspend fun login(email: String, password: String, onStatus: ((String) -> Unit)? = null) = withContext(Dispatchers.IO) {
        val (a, r, u) = try {
            api.login(email, password)
        } catch (e: AuthException) {
            if (e.code != "CAPTCHA_REQUIRED") throw e
            onStatus?.invoke("正在完成安全验证…")
            var lastErr: AuthException = e
            var solved: Triple<String, String, UserState>? = null
            repeat(2) {
                if (solved == null) {
                    try {
                        val cap = api.fetchCaptcha()
                        val nonce = solveCaptcha(cap.challenge, cap.difficulty)
                            ?: throw AuthException("CAPTCHA_TIMEOUT", "安全验证超时，请稍后重试")
                        solved = api.login(email, password, cap.challenge, nonce)
                    } catch (ce: AuthException) {
                        lastErr = ce
                        if (ce.code != "CAPTCHA_REQUIRED" && ce.code != "CAPTCHA_INVALID") throw ce
                    }
                }
            }
            solved ?: throw lastErr
        }
        saveSession(a, r, u)
    }

    suspend fun deleteAccount(password: String) = withContext(Dispatchers.IO) {
        api.deleteAccount(password)
        clearLocal()
    }

    suspend fun register(email: String, password: String, nickname: String?, challenge: String, nonce: String) = withContext(Dispatchers.IO) {
        val (a, r, u) = api.register(email, password, nickname, challenge, nonce)
        saveSession(a, r, u)
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        api.logout()
        clearLocal()
    }

    fun clearLocal() {
        try { tokenStore.clear() } catch (_: Exception) {}
        _user.value = null
    }

    suspend fun updateUser(user: UserState) = withContext(Dispatchers.IO) {
        tokenStore.updateUser(user)
        _user.value = user
    }

    suspend fun refreshUser(): UserState? = withContext(Dispatchers.IO) {
        if (_user.value == null) return@withContext null
        try {
            val fresh = api.me()
            if (_user.value == null) return@withContext null
            updateUser(fresh)
            fresh
        } catch (e: NetworkUnavailableException) { null }
        catch (e: AuthException) { if (e.sessionExpired) clearLocal(); null }
        catch (_: Exception) { null }
    }

    suspend fun fetchCaptcha(): CaptchaChallenge? = withContext(Dispatchers.IO) {
        try { api.fetchCaptcha() } catch (_: Exception) { null }
    }

    suspend fun solveCaptcha(challenge: String, difficulty: Int): String? = withContext(Dispatchers.Default) {
        val deadline = System.currentTimeMillis() + 60_000
        val md = MessageDigest.getInstance("SHA-256")
        var nonce = 0L
        while (System.currentTimeMillis() < deadline) {
            val cand = nonce.toString()
            val hash = md.digest((challenge + cand).toByteArray(Charsets.UTF_8))
            val zeros = captchaLeadingZeroNibbles(hash)
            if (zeros >= difficulty) return@withContext cand
            nonce++
        }
        null
    }
}