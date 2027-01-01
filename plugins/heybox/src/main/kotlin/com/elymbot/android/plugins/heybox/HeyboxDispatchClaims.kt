package com.elymbot.android.plugins.heybox

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.BitSet

/**
 * Fixed-size, conservative dispatch history. The digest includes the account and target.
 * A collision can reject a new dispatch, but an attempted dispatch is never forgotten
 * during this handle's lifetime. The host persists its own delivery outcome.
 */
internal class HeyboxDispatchClaims {
    private val bits = BitSet(1 shl 20)

    @Synchronized fun contains(key: String): Boolean = positions(key).all(bits::get)

    @Synchronized fun claim(key: String): Boolean {
        val positions = positions(key)
        if (positions.all(bits::get)) return false
        positions.forEach(bits::set)
        return true
    }

    private fun positions(key: String): IntArray {
        val digest = ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8)))
        return IntArray(4) { digest.int and ((1 shl 20) - 1) }
    }
}
