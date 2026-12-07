package com.badfactory.share2discord

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import java.util.regex.Matcher
import java.util.regex.Pattern

class ShareToDiscordActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val rawText = intent?.getStringExtra(Intent.EXTRA_TEXT)
        if (rawText.isNullOrBlank()) {
            finish()
            return
        }

        val configManager = ConfigManager(applicationContext)
        val config = configManager.getCachedConfig()
        val targetText = resolveText(rawText, config)

        if (targetText != null) {
            sendToDiscord(targetText)
        }

        // 다음 공유를 위해 백그라운드에서 config.json 갱신
        configManager.refreshInBackground()
        finish()
    }

    private fun resolveText(rawText: String, config: ProxyConfig): String? {
        val urlPattern = Pattern.compile("https?://\\S+")
        val matcher = urlPattern.matcher(rawText)

        if (!matcher.find()) {
            return if (config.fallbackToOriginal) stripQueryAndFragment(rawText.trim()) else null
        }

        matcher.reset()
        val sb = StringBuffer()
        var anyResolved = false

        while (matcher.find()) {
            val matchedUrl = matcher.group()
            val resolvedUrl = resolveSingleUrl(matchedUrl, config)
            if (resolvedUrl != null) {
                anyResolved = true
                matcher.appendReplacement(sb, Matcher.quoteReplacement(resolvedUrl))
            } else {
                val cleanedFallback = stripQueryAndFragment(matchedUrl)
                matcher.appendReplacement(sb, Matcher.quoteReplacement(cleanedFallback))
            }
        }
        matcher.appendTail(sb)

        val result = sb.toString()
        return if (anyResolved || config.fallbackToOriginal) {
            result
        } else {
            null
        }
    }

    private fun resolveSingleUrl(rawUrl: String, config: ProxyConfig): String? {
        val uri = try {
            Uri.parse(rawUrl.trim())
        } catch (_: Exception) {
            return stripQueryAndFragment(rawUrl)
        }

        val host = uri.host?.lowercase() ?: return stripQueryAndFragment(rawUrl)
        val cleanHost = host.removePrefix("www.").removePrefix("mobile.")
        val proxyHost = findProxyHost(host, config)
        val targetHost = proxyHost ?: if (config.fallbackToOriginal) (uri.host ?: host) else return null

        // 유튜브 도메인은 무조건 https://<targetHost>/<videoId> 단축 주소 형태로 반환
        if (cleanHost == "youtube.com" || cleanHost == "m.youtube.com" || cleanHost == "youtu.be") {
            val videoId = extractYoutubeVideoId(cleanHost, uri)
            if (videoId != null) {
                return "https://$targetHost/$videoId"
            }
        }

        val cleanInput = stripQueryAndFragment(rawUrl)
        val cleanUri = try {
            Uri.parse(cleanInput)
        } catch (_: Exception) {
            return cleanInput
        }
        val normalizedPath = normalizePathForHost(host, cleanUri.encodedPath ?: "")

        return if (proxyHost != null || config.fallbackToOriginal) {
            buildCleanUrl(
                scheme = cleanUri.scheme ?: "https",
                host = targetHost,
                encodedPath = normalizedPath
            )
        } else {
            null
        }
    }

    private fun extractYoutubeVideoId(cleanHost: String, uri: Uri): String? {
        val path = uri.encodedPath ?: ""

        // 1) youtu.be/<videoId>
        if (cleanHost == "youtu.be") {
            return path.trim('/').substringBefore('/').takeIf { it.isNotBlank() }
        }

        // 2) /watch?v=<videoId>
        if (path == "/watch") {
            return uri.getQueryParameter("v")?.takeIf { it.isNotBlank() }
        }

        // 3) /shorts/<videoId>, /live/<videoId>, /embed/<videoId>, /v/<videoId> 등
        val segments = path.trim('/').split('/').filter { it.isNotBlank() }
        if (segments.size >= 2 && segments[0] in setOf("shorts", "live", "embed", "v")) {
            return segments[1]
        }

        return null
    }

    private fun findProxyHost(host: String, config: ProxyConfig): String? {
        config.proxies[host]?.firstOrNull()?.let { return it }

        val withoutWww = host.removePrefix("www.")
        config.proxies[withoutWww]?.firstOrNull()?.let { return it }

        if (host == "mobile.x.com") {
            config.proxies["x.com"]?.firstOrNull()?.let { return it }
        }
        if (host == "mobile.twitter.com") {
            config.proxies["twitter.com"]?.firstOrNull()?.let { return it }
        }

        return null
    }

    private fun normalizePathForHost(host: String, encodedPath: String): String {
        val cleanHost = host.removePrefix("www.").removePrefix("mobile.")
        if (cleanHost == "x.com" || cleanHost == "twitter.com") {
            val statusMatch = Regex("^(/[^/]+/status/\\d+)(?:/.*)?$").find(encodedPath)
            if (statusMatch != null) {
                return statusMatch.groupValues[1]
            }
        }
        return encodedPath
    }

    private fun buildCleanUrl(scheme: String, host: String, encodedPath: String): String {
        val safePath = if (encodedPath.isEmpty() || encodedPath.startsWith("/")) {
            encodedPath
        } else {
            "/$encodedPath"
        }
        return "$scheme://$host$safePath"
    }

    private fun stripQueryAndFragment(value: String): String {
        val qIdx = value.indexOf('?')
        val hIdx = value.indexOf('#')
        val cutIdx = when {
            qIdx >= 0 && hIdx >= 0 -> minOf(qIdx, hIdx)
            qIdx >= 0 -> qIdx
            hIdx >= 0 -> hIdx
            else -> -1
        }
        return if (cutIdx >= 0) value.substring(0, cutIdx) else value
    }

    private fun sendToDiscord(urlToShare: String) {
        val discordIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, urlToShare)
            setPackage("com.discord")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        try {
            startActivity(discordIntent)
        } catch (_: ActivityNotFoundException) {
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, urlToShare)
                    },
                    null
                )
            )
        }
    }
}
