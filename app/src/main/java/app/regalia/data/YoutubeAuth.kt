package app.regalia.data

import android.content.Context
import java.security.MessageDigest

interface YoutubeAuth {
    val cookies: String
    val signedIn: Boolean
    fun save(cookieHeader: String)
    fun clear()
}

object NoopYoutubeAuth : YoutubeAuth {
    override val cookies: String = ""
    override val signedIn: Boolean = false
    override fun save(cookieHeader: String) = Unit
    override fun clear() = Unit
}

private fun parseCookie(cookieHeader: String, name: String): String? {
    for (part in cookieHeader.split(';')) {
        val eq = part.indexOf('=')
        if (eq <= 0) continue
        if (part.substring(0, eq).trim() == name) {
            return part.substring(eq + 1).trim().takeIf { it.isNotEmpty() }
        }
    }
    return null
}

internal fun hasYoutubeAuthCookies(cookieHeader: String): Boolean =
    parseCookie(cookieHeader, "__Secure-3PAPISID") != null || parseCookie(cookieHeader, "SAPISID") != null

internal fun sapisidHash(
    cookieHeader: String,
    origin: String = "https://www.youtube.com",
    nowSeconds: Long = System.currentTimeMillis() / 1000L
): String? {
    val sapisid = parseCookie(cookieHeader, "__Secure-3PAPISID")
        ?: parseCookie(cookieHeader, "SAPISID")
        ?: return null
    val digest = MessageDigest.getInstance("SHA-1")
        .digest("$nowSeconds $sapisid $origin".toByteArray(Charsets.UTF_8))
    val hex = digest.joinToString("") { "%02x".format(it) }
    return "SAPISIDHASH ${nowSeconds}_$hex"
}

class PrefsYoutubeAuth(context: Context) : YoutubeAuth {
    private val prefs by lazy { context.getSharedPreferences("youtube_auth", Context.MODE_PRIVATE) }

    override val cookies: String
        get() = prefs.getString("cookie", "").orEmpty()

    override val signedIn: Boolean
        get() = hasYoutubeAuthCookies(cookies)

    override fun save(cookieHeader: String) {
        val trimmed = cookieHeader.trim()
        if (hasYoutubeAuthCookies(trimmed)) {
            prefs.edit().putString("cookie", trimmed).apply()
        }
    }

    override fun clear() {
        prefs.edit().remove("cookie").apply()
        clearDomainCookies(
            listOf(
                "www.youtube.com",
                "music.youtube.com",
                "m.youtube.com",
                "youtube.com",
                ".youtube.com",
                "accounts.google.com",
                "google.com",
                ".google.com"
            )
        )
    }
}
