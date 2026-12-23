package com.example.ai

import com.example.model.UiNode
import com.example.model.UiTreeSnapshot

/**
 * Privacy & Financial Safety Hardening:
 * - Masks password, PIN, MPIN, OTP, CVV, and long numeric card/ID strings before any UI tree leaves the phone.
 * - Detects UPI / Banking / Wallet / Payment apps so 540p Vision screenshots are blocked and sensitive steps pause for confirmation.
 */
object PrivacyGuard {

    private val SENSITIVE_BANKING_TOKENS = listOf(
        "phonepe",
        "com.google.android.apps.nbu.paisa",
        "paytm",
        "bhim",
        "in.org.npci.upiapp",
        "cred",
        "mobikwik",
        "freecharge",
        "slice",
        "jupiter",
        "fi.money",
        "sbi",
        "hdfc",
        "icici",
        "axis",
        "kotak",
        "pnb",
        "bob",
        "canara",
        "unionbank",
        "netbanking",
        "mobilebanking",
        "paypal",
        "razorpay",
        "binance",
        "coinbase",
        "zerodha",
        "groww",
        "upstox"
    )

    private val SENSITIVE_FIELD_HINTS = listOf(
        "password", "passwd", "passcode", "mpin", "pin_input", "enter pin", "upi pin",
        "cvv", "cvc", "security code", "otp", "verification code", "card number", "account number"
    )

    private val LONG_DIGIT_SECRET = Regex("""\b(?:\d[\s-]?){12,19}\b""")
    private val PIN_OTP_INLINE = Regex("""(?i)\b(otp|pin|mpin|cvv|passcode)\s*[:=-]?\s*\d{4,8}\b""")

    fun isSensitiveBankingApp(packageName: String): Boolean {
        val pkg = packageName.trim().lowercase()
        if (pkg.isBlank()) return false
        return SENSITIVE_BANKING_TOKENS.any { token -> token in pkg }
    }

    fun isPasswordOrSecretNode(node: UiNode): Boolean {
        if (node.isPassword) return true
        val res = node.resourceId.lowercase()
        val desc = node.contentDesc.lowercase()
        val hintText = if (node.editable) node.text.lowercase() else ""
        return SENSITIVE_FIELD_HINTS.any { kw ->
            kw in res || kw in desc || kw in hintText
        }
    }

    fun redactText(raw: String): String {
        if (raw.isBlank()) return raw
        var out = LONG_DIGIT_SECRET.replace(raw, "[REDACTED_NUMBER]")
        out = PIN_OTP_INLINE.replace(out) { match ->
            "${match.groupValues[1]}: [REDACTED]"
        }
        return out
    }

    fun sanitizeForCloud(snapshot: UiTreeSnapshot): UiTreeSnapshot {
        if (snapshot.nodes.isEmpty()) return snapshot
        val sanitizedNodes = snapshot.nodes.map { node ->
            when {
                isPasswordOrSecretNode(node) -> node.copy(
                    text = if (node.text.isNotBlank()) "[REDACTED_PASSWORD]" else "",
                    isPassword = true
                )
                else -> {
                    val safeText = redactText(node.text)
                    val safeDesc = redactText(node.contentDesc)
                    if (safeText == node.text && safeDesc == node.contentDesc) {
                        node
                    } else {
                        node.copy(text = safeText, contentDesc = safeDesc)
                    }
                }
            }
        }
        return snapshot.copy(nodes = sanitizedNodes)
    }

    fun shouldBlockVisionScreenshot(snapshot: UiTreeSnapshot): Boolean {
        if (isSensitiveBankingApp(snapshot.packageName)) return true
        return snapshot.nodes.any { node ->
            node.isPassword && (node.editable || node.text.isNotBlank())
        }
    }
}
