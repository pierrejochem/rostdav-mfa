package app.rustmfa.vault

import app.rustmfa.vault.OtpAuthException.Reason
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

object OtpAuthUri {
    private const val SCHEME = "otpauth://"

    fun parse(uri: String, newId: () -> String = { newAccountId() }): OtpAccount {
        if (!uri.regionMatches(0, SCHEME, 0, SCHEME.length, ignoreCase = true)) {
            throw OtpAuthException(Reason.NotOtpAuth)
        }
        var rest = uri.substring(SCHEME.length)
        rest.indexOf('#').let { if (it >= 0) rest = rest.substring(0, it) }
        val queryStart = rest.indexOf('?')
        val pathPart = if (queryStart >= 0) rest.substring(0, queryStart) else rest
        val queryPart = if (queryStart >= 0) rest.substring(queryStart + 1) else ""

        val slash = pathPart.indexOf('/')
        val typeText = if (slash >= 0) pathPart.substring(0, slash) else pathPart
        val labelText = if (slash >= 0) pathPart.substring(slash + 1) else ""
        val type = when (typeText.lowercase()) {
            "totp" -> OtpType.TOTP
            "hotp" -> OtpType.HOTP
            else -> throw OtpAuthException(Reason.UnknownType)
        }

        val params = HashMap<String, String>()
        for (pair in queryPart.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = percentDecode(if (eq >= 0) pair.substring(0, eq) else pair)
            // form encoding in values, as Android's Uri.getQueryParameter and PHP urlencode use: '+' is a space
            val value = percentDecode(if (eq >= 0) pair.substring(eq + 1) else "", plusIsSpace = true)
            params.putIfAbsent(key, value)
        }

        val secretText = params["secret"] ?: throw OtpAuthException(Reason.MissingSecret)
        val secret = try {
            Base32.decode(secretText)
        } catch (e: Exception) {
            throw OtpAuthException(Reason.BadSecret)
        }
        if (secret.isEmpty()) throw OtpAuthException(Reason.BadSecret)

        val algorithm = params["algorithm"]?.let { name ->
            OtpAlgorithm.entries.firstOrNull { it.uriName.equals(name, ignoreCase = true) }
                ?: throw OtpAuthException(Reason.BadAlgorithm)
        } ?: OtpAlgorithm.SHA1
        val digits = params["digits"]?.let {
            it.toIntOrNull()?.takeIf { d -> d == 6 || d == 8 } ?: throw OtpAuthException(Reason.BadDigits)
        } ?: 6
        val period = params["period"]?.let {
            it.toIntOrNull()?.takeIf { p -> p in 1..3600 } ?: throw OtpAuthException(Reason.BadPeriod)
        } ?: 30
        val counter = if (type == OtpType.HOTP) {
            val text = params["counter"] ?: throw OtpAuthException(Reason.MissingCounter)
            text.toLongOrNull()?.takeIf { it >= 0 } ?: throw OtpAuthException(Reason.BadCounter)
        } else {
            0L
        }

        // The Key URI format allows spaces after the issuer colon; they are not part of the account name. So a
        // name that starts with a space cannot round-trip behind an issuer (build then parse drops the spaces).
        var issuer = ""
        val name: String
        val literal = labelText.indexOf(':')
        val encoded = if (literal >= 0) -1 else labelText.indexOf("%3A", ignoreCase = true)
        if (literal >= 0) {
            issuer = percentDecode(labelText.substring(0, literal))
            name = percentDecode(labelText.substring(literal + 1)).trimStart()
        } else if (encoded >= 0) {
            issuer = percentDecode(labelText.substring(0, encoded))
            name = percentDecode(labelText.substring(encoded + 3)).trimStart()
        } else {
            name = percentDecode(labelText)
        }
        if (name.isEmpty()) throw OtpAuthException(Reason.MissingLabel)
        // An empty issuer parameter says nothing; it does not erase the issuer prefix in the label.
        params["issuer"]?.takeIf { it.isNotEmpty() }?.let { issuer = it }

        return OtpAccount(newId(), type, issuer, name, secret, algorithm, digits, period, counter)
    }

    fun build(account: OtpAccount): String {
        val sb = StringBuilder(SCHEME)
        sb.append(if (account.type == OtpType.TOTP) "totp" else "hotp").append('/')
        if (account.issuer.isNotEmpty()) sb.append(percentEncode(account.issuer)).append(':')
        else if (account.label.contains(':')) sb.append(':')
        sb.append(percentEncode(account.label))
        sb.append("?secret=").append(Base32.encode(account.secret).trimEnd('='))
        if (account.issuer.isNotEmpty()) sb.append("&issuer=").append(percentEncode(account.issuer))
        if (account.algorithm != OtpAlgorithm.SHA1) sb.append("&algorithm=").append(account.algorithm.uriName)
        if (account.digits != 6) sb.append("&digits=").append(account.digits)
        if (account.type == OtpType.TOTP) {
            if (account.period != 30) sb.append("&period=").append(account.period)
        } else {
            sb.append("&counter=").append(account.counter)
        }
        return sb.toString()
    }

    /**
     * Percent-decodes [text] as UTF-8; with [plusIsSpace] (query values only) a '+' is a space, a real plus is %2B.
     * A '%' not followed by two ASCII hex digits stays literal. A lone surrogate in [text] or decoded bytes that are
     * not valid UTF-8 throw [Reason.BadEncoding] instead of turning into replacement characters.
     */
    private fun percentDecode(text: String, plusIsSpace: Boolean = false): String {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '%' && i + 2 < text.length && hex(text[i + 1]) >= 0 && hex(text[i + 2]) >= 0) {
                out.write(hex(text[i + 1]) * 16 + hex(text[i + 2]))
                i += 3
            } else if (c == '+' && plusIsSpace) {
                out.write(' '.code)
                i++
            } else {
                val cp = text.codePointAt(i)
                if (cp in 0xD800..0xDFFF) { // codePointAt returns a surrogate only when it is unpaired
                    throw OtpAuthException(Reason.BadEncoding)
                }
                out.write(String(Character.toChars(cp)).toByteArray(Charsets.UTF_8))
                i += Character.charCount(cp)
            }
        }
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(out.toByteArray())).toString()
        } catch (e: CharacterCodingException) {
            throw OtpAuthException(Reason.BadEncoding)
        }
    }

    /** ASCII hex only: Character.digit would also accept other scripts' digits, such as Arabic-Indic ones. */
    private fun hex(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun percentEncode(text: String): String {
        val sb = StringBuilder()
        for (b in text.toByteArray(Charsets.UTF_8)) {
            val v = b.toInt() and 0xFF
            val c = v.toChar()
            if (v < 0x80 && (c.isLetterOrDigit() || c in "-._~")) {
                sb.append(c)
            } else {
                sb.append('%').append("0123456789ABCDEF"[v shr 4]).append("0123456789ABCDEF"[v and 15])
            }
        }
        return sb.toString()
    }
}
