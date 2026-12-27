package app.regalia.domain

private val scArtSizeRegex = Regex("""-(large|t67x67|t120x120|t200x200|t300x300|badge|small|tiny|mini|crop)\.""")
private val googleWhRegex = Regex("""=w\d+-h\d+[^&\s]*""")
private val googleSRegex = Regex("""=s\d+[^&\s]*""")
private val ytThumbRegex = Regex("""/(default|mqdefault|hqdefault)\.jpg(\?.*)?$""")

fun highResArtworkUrl(url: String): String {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return ""
    val secure = if (trimmed.startsWith("http://", ignoreCase = true)) {
        "https://" + trimmed.substring(7)
    } else trimmed
    val lower = secure.lowercase()
    return when {
        "sndcdn.com" in lower || "soundcloud.com" in lower ->
            secure.replace(scArtSizeRegex, "-t500x500.")
        "lh3.googleusercontent.com" in lower || "yt3.ggpht.com" in lower || "yt3.googleusercontent.com" in lower ->
            when {
                googleWhRegex.containsMatchIn(secure) -> secure.replace(googleWhRegex, "=w1080-h1080-l90-rj")
                googleSRegex.containsMatchIn(secure) -> secure.replace(googleSRegex, "=s1080")
                else -> secure
            }
        "i.ytimg.com" in lower || "img.youtube.com" in lower ->
            secure.replace(ytThumbRegex) { match ->
                "/sddefault.jpg" + match.groupValues[2]
            }
        else -> secure
    }
}
