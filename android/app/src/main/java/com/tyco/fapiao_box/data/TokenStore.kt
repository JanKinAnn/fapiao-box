package com.tyco.fapiao_box.data

import com.tyco.fapiao_box.model.UserState
import org.json.JSONObject
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class StoredSession(val accessToken: String? = null, val refreshToken: String? = null, val user: UserState? = null) {
    val hasAccessToken: Boolean get() = !accessToken.isNullOrEmpty()
    val hasRefreshToken: Boolean get() = !refreshToken.isNullOrEmpty()
    val hasUser: Boolean get() = user != null
}

/** 令牌与缓存用户状态：使用与 flutter_secure_storage 相同的 key 和 JSON 结构。 */
class TokenStore(private val secure: SecureStore) {
    private val lock = ReentrantLock()

    private val kSession = "auth_session_v2"
    private val kAccess = "auth_access_token"
    private val kRefresh = "auth_refresh_token"
    private val kUser = "auth_user_json"

    private fun encode(s: StoredSession): String = JSONObject().apply {
        put("accessToken", s.accessToken ?: JSONObject.NULL)
        put("refreshToken", s.refreshToken ?: JSONObject.NULL)
        put("user", s.user?.toJson() ?: JSONObject.NULL)
    }.toString()

    private fun decode(raw: String): StoredSession? {
        return try {
            val o = JSONObject(raw)
            val access = if (o.has("accessToken") && !o.isNull("accessToken")) o.optString("accessToken") else null
            val refresh = if (o.has("refreshToken") && !o.isNull("refreshToken")) o.optString("refreshToken") else null
            var user: UserState? = null
            val u = o.optJSONObject("user")
            if (u != null) { try { user = UserState.fromJson(u) } catch (_: Exception) {} }
            val s = StoredSession(access?.takeIf { it.isNotEmpty() }, refresh?.takeIf { it.isNotEmpty() }, user)
            if (!s.hasAccessToken && !s.hasRefreshToken && !s.hasUser) null else s
        } catch (_: Exception) { null }
    }

    fun readSession(): StoredSession? {
        return try {
            val raw = secure.read(kSession)
            if (!raw.isNullOrEmpty()) {
                val s = decode(raw)
                if (s != null) return s
            }
            val access = secure.read(kAccess)
            val refresh = secure.read(kRefresh)
            val rawUser = secure.read(kUser)
            var user: UserState? = null
            if (!rawUser.isNullOrEmpty()) {
                try { user = UserState.fromJson(JSONObject(rawUser)) } catch (_: Exception) {}
            }
            val s = StoredSession(access?.takeIf { it.isNotEmpty() }, refresh?.takeIf { it.isNotEmpty() }, user)
            if (!s.hasAccessToken && !s.hasRefreshToken && !s.hasUser) return null
            try { secure.write(kSession, encode(s)); deleteLegacy() } catch (_: Exception) {}
            s
        } catch (_: Exception) { null }
    }

    private fun deleteLegacy() {
        secure.delete(kAccess); secure.delete(kRefresh); secure.delete(kUser)
    }

    fun saveSession(access: String, refresh: String, user: UserState) = lock.withLock {
        secure.write(kSession, encode(StoredSession(access, refresh, user)))
        deleteLegacy()
    }

    fun updateUser(user: UserState) = lock.withLock {
        val cur = readSession()
        secure.write(kSession, encode(StoredSession(cur?.accessToken, cur?.refreshToken, user)))
        deleteLegacy()
    }

    fun clear() = lock.withLock {
        secure.delete(kSession); deleteLegacy()
    }

    fun <T> runExclusive(action: () -> T): T = lock.withLock { action() }

    val accessToken: String? get() = readSession()?.accessToken
    val refreshToken: String? get() = readSession()?.refreshToken
}