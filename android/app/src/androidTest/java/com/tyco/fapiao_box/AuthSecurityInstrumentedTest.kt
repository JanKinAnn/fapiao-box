package com.tyco.fapiao_box

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tyco.fapiao_box.data.SecureStore
import com.tyco.fapiao_box.data.TokenStore
import com.tyco.fapiao_box.model.UserState
import com.tyco.fapiao_box.service.ApiClient
import com.tyco.fapiao_box.service.AuthException
import com.tyco.fapiao_box.service.AuthService
import com.tyco.fapiao_box.service.captchaLeadingZeroNibbles
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * 第二批客户端安全联动 instrumented 测试：真实 TokenStore/SecureStore + 本机 ServerSocket HTTP 桩。
 */
@RunWith(AndroidJUnit4::class)
class AuthSecurityInstrumentedTest {
    private lateinit var ctx: Context
    private lateinit var server: TinyHttpServer

    data class Recorded(val method: String, val path: String, val headers: Map<String, String>, val body: String)
    class TinyHttpServer(val handler: (Recorded) -> Triple<Int, String, String>) {
        private val ss = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        @Volatile private var running = true
        val port: Int get() = ss.localPort
        val requests = ConcurrentLinkedQueue<Recorded>()

        init {
            Thread {
                while (running) {
                    try {
                        val sock = ss.accept()
                        Thread { handle(sock) }.apply { isDaemon = true }.start()
                    } catch (_: Exception) {
                        if (!running) break
                    }
                }
            }.apply { isDaemon = true; start() }
        }

        private fun handle(sock: Socket) {
            try {
                sock.soTimeout = 8000
                val br = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.ISO_8859_1))
                val line = br.readLine() ?: run { sock.close(); return }
                val parts = line.split(" ")
                if (parts.size < 2) { sock.close(); return }
                val headers = LinkedHashMap<String, String>()
                while (true) {
                    val h = br.readLine() ?: break
                    if (h.isEmpty()) break
                    val idx = h.indexOf(':')
                    if (idx > 0) headers[h.substring(0, idx).trim().lowercase()] = h.substring(idx + 1).trim()
                }
                val len = headers["content-length"]?.toIntOrNull() ?: 0
                val sb = StringBuilder()
                for (i in 0 until len) {
                    val ch = br.read()
                    if (ch < 0) break
                    sb.append(ch.toChar())
                }
                val rec = Recorded(parts[0], parts[1], headers, sb.toString())
                requests.add(rec)
                val (status, ct, respBody) = handler(rec)
                val bytes = respBody.toByteArray(StandardCharsets.UTF_8)
                val head = buildString {
                    append("HTTP/1.1 $status Resp\r\n")
                    append("Content-Type: $ct; charset=utf-8\r\n")
                    append("Content-Length: ${bytes.size}\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(StandardCharsets.US_ASCII)
                val out = sock.getOutputStream()
                out.write(head)
                out.write(bytes)
                out.flush()
                sock.close()
            } catch (_: Exception) {
                try { sock.close() } catch (_: Exception) {}
            }
        }

        fun close() {
            running = false
            try { ss.close() } catch (_: Exception) {}
        }
    }

    @Before fun setUp() {
        ctx = InstrumentationRegistry.getInstrumentation().targetContext
        ctx.getSharedPreferences("fapiao_native_secure", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() {
        if (::server.isInitialized) server.close()
        ctx.getSharedPreferences("fapiao_native_secure", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun newClient(): Pair<ApiClient, TokenStore> {
        val ts = TokenStore(SecureStore(ctx))
        val api = ApiClient(ts)
        val f = ApiClient::class.java.getDeclaredField("baseUrl")
        f.isAccessible = true
        f.set(api, "http://127.0.0.1:${server.port}/api/v1")
        return api to ts
    }

    private fun userJson(id: Long = 9001L, email: String = "client-test@example.com"): String =
        UserState(id = id, email = email, plan = "free").toJson().toString()

    @Test fun deleteAccountSendsPasswordBodyAndWrongPasswordDoesNotRefreshOrRetry() {
        var deleteCount = 0
        var refreshCount = 0
        server = TinyHttpServer { req ->
            when {
                req.path == "/api/v1/me" && req.method == "DELETE" -> {
                    deleteCount++
                    val pwd = JSONObject(req.body).optString("password")
                    if (pwd == "CorrectPass123") {
                        Triple(204, "application/json", "")
                    } else {
                        Triple(401, "application/json", """{"error":{"code":"WRONG_PASSWORD","message":"当前密码错误，请重新输入"}}""")
                    }
                }
                req.path == "/api/v1/auth/refresh" -> {
                    refreshCount++
                    Triple(200, "application/json", """{"accessToken":"rotated","refreshToken":"r2","user":${userJson()}}""")
                }
                else -> Triple(404, "application/json", "{}")
            }
        }
        val (api, ts) = newClient()
        val u = UserState(id = 9001L, email = "client-test@example.com")
        ts.saveSession("good-access", "good-refresh", u)

        // 错密码：应抛 WRONG_PASSWORD，且不触发 refresh、不重发 DELETE
        try {
            api.deleteAccount("WrongPass123")
            fail("错密码应抛 AuthException")
        } catch (e: AuthException) {
            assertEquals("WRONG_PASSWORD", e.code)
            assertEquals(401, e.statusCode)
        }
        assertEquals(1, deleteCount)
        assertEquals(0, refreshCount)
        // 会话未被误清
        assertEquals("good-refresh", ts.refreshToken)

        // 正确密码：DELETE 实际携带 JSON body password（HttpURLConnection DELETE 写体修复验证）
        api.deleteAccount("CorrectPass123")
        assertEquals(2, deleteCount)
        val delReqs = server.requests.filter { it.method == "DELETE" && it.path == "/api/v1/me" }
        assertEquals("WrongPass123", JSONObject(delReqs[0].body).getString("password"))
        assertEquals("CorrectPass123", JSONObject(delReqs[1].body).getString("password"))
    }

    @Test fun changePasswordSavesNewTokensAtomicallyAndNextRequestUsesNewAccessToken() {
        var sawMeAuth: String? = null
        server = TinyHttpServer { req ->
            when {
                req.path == "/api/v1/me/password" -> {
                    Triple(200, "application/json",
                        """{"user":${userJson()},"accessToken":"new-access-after-pw","refreshToken":"same-refresh-kept"}""")
                }
                req.path == "/api/v1/me" && req.method == "GET" -> {
                    sawMeAuth = req.headers["authorization"]
                    Triple(200, "application/json", userJson())
                }
                else -> Triple(404, "application/json", "{}")
            }
        }
        val (api, ts) = newClient()
        ts.saveSession("old-access-before-pw", "same-refresh-kept", UserState(9001L, "client-test@example.com"))

        val updated = api.changePassword("OldPass123", "NewStrongPass456")
        assertEquals("client-test@example.com", updated.email)
        assertEquals("new-access-after-pw", ts.accessToken)
        assertEquals("same-refresh-kept", ts.refreshToken)

        val me = api.me()
        assertEquals(9001L, me.id)
        assertEquals("Bearer new-access-after-pw", sawMeAuth)
    }

    @Test fun loginAutoSolvesPowOnCaptchaRequiredAndStoresSession() = runBlocking {
        val challengeText = "test-pow-challenge-abc123"
        val diff = 3 // 3 个前导 0 nibble（十六进制 3 位 0）在测试中求解很快
        var firstPlainLogin = 0
        var powAttemptCount = 0
        var sawValidPoW = false

        server = TinyHttpServer { req ->
            when {
                req.path == "/api/v1/auth/login" && req.method == "POST" -> {
                    val o = JSONObject(req.body)
                    val cap = o.optJSONObject("captcha")
                    if (cap == null) {
                        firstPlainLogin++
                        Triple(400, "application/json", """{"error":{"code":"CAPTCHA_REQUIRED","message":"登录尝试次数较多，请完成安全验证后重试"}}""")
                    } else {
                        powAttemptCount++
                        val ch = cap.getString("challenge")
                        val nonce = cap.getString("nonce")
                        val hex = MessageDigest.getInstance("SHA-256")
                            .digest((ch + nonce).toByteArray(StandardCharsets.UTF_8))
                            .joinToString("") { "%02x".format(it) }
                        if (ch == challengeText && hex.startsWith("0".repeat(diff))) {
                            sawValidPoW = true
                            Triple(200, "application/json",
                                """{"accessToken":"login-at","refreshToken":"login-rt","user":${userJson()}}""")
                        } else {
                            Triple(400, "application/json", """{"error":{"code":"CAPTCHA_INVALID","message":"人机验证失败"}}""")
                        }
                    }
                }
                req.path == "/api/v1/auth/captcha" -> {
                    Triple(200, "application/json",
                        """{"challenge":"$challengeText","difficulty":$diff,"expiresIn":300}""")
                }
                else -> Triple(404, "application/json", "{}")
            }
        }

        val ts = TokenStore(SecureStore(ctx))
        val api = ApiClient(ts)
        val f = ApiClient::class.java.getDeclaredField("baseUrl")
        f.isAccessible = true
        f.set(api, "http://127.0.0.1:${server.port}/api/v1")
        val auth = AuthService(ts, api)

        val statuses = mutableListOf<String>()
        auth.login("client-test@example.com", "Password123") { statuses.add(it) }

        assertEquals(1, firstPlainLogin)
        assertEquals(1, powAttemptCount)
        assertTrue(sawValidPoW)
        assertTrue(statuses.contains("正在完成安全验证…"))
        assertNotNull(ts.accessToken)
        assertEquals("login-at", ts.accessToken)
        assertEquals("login-rt", ts.refreshToken)
        assertEquals("client-test@example.com", auth.currentUser()?.email)
    }
}
