package com.tyco.fapiao_box

import com.tyco.fapiao_box.service.captchaLeadingZeroNibbles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class CaptchaTest {
    @Test fun countsLeadingZeroNibbles() {
        assertEquals(0, captchaLeadingZeroNibbles(byteArrayOf(0x12, 0x00)))
        assertEquals(1, captchaLeadingZeroNibbles(byteArrayOf(0x0A, 0x10)))
        assertEquals(3, captchaLeadingZeroNibbles(byteArrayOf(0x00, 0x0A, 0x10)))
        assertEquals(4, captchaLeadingZeroNibbles(byteArrayOf(0x00, 0x00, 0x7F)))
        assertEquals(5, captchaLeadingZeroNibbles(byteArrayOf(0x00, 0x00, 0x01)))
    }

    @Test fun powSolverFindsValidNonce() {
        val challenge = "fapiao-box-captcha-test"
        val difficulty = 3
        val md = MessageDigest.getInstance("SHA-256")
        var found: String? = null
        for (n in 0L until 200_000L) {
            val cand = n.toString()
            val hash = md.digest((challenge + cand).toByteArray(Charsets.UTF_8))
            if (captchaLeadingZeroNibbles(hash) >= difficulty) { found = cand; break }
        }
        assertNotNull("应在有限步内找到满足难度的 nonce", found)
        val hex = MessageDigest.getInstance("SHA-256")
            .digest((challenge + found!!).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertTrue(hex.startsWith("000"))
    }
}