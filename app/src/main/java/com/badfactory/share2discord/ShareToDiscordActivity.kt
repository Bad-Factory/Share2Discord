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

        try {
            configManager.refreshInBackground()
        } catch (_: Throwable) {
        }
        finish()
    }

    private fun resolveText(rawText: String, config: ProxyConfig): String? {
        val urlPattern = Pattern.compile("https?://\\S+")
        val matcher = urlPattern.matcher(rawText)

        if (!matcher.find()) {
            val trimmed = rawText.trim()
            return if (config.fallbackToOriginal) {
                if (config.stripQueryAndFragment) stripQueryAndFragment(trimmed) else trimmed
            } else {
                null
            }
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
                val fallback = if (config.stripQueryAndFragment) stripQueryAndFragment(matchedUrl) else matchedUrl
                matcher.appendReplacement(sb, Matcher.quoteReplacement(fallback))
            }
        }
        matcher.appendTail(sb)

        val result = sb.toString()
        return if (anyResolved || config.fallbackToOriginal) result else null
    }

    private fun resolveSingleUrl(rawUrl: String, config: ProxyConfig): String? {
        val trimmed = rawUrl.trim()
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
            ?: return if (config.stripQueryAndFragment) stripQueryAndFragment(trimmed) else trimmed

        val host = uri.host?.lowercase()
            ?: return if (config.stripQueryAndFragment) stripQueryAndFragment(trimmed) else trimmed

        val matchedRule = findMatchingRule(host, config.rules)
        val targetHost = resolveTargetHost(host, matchedRule, config)
            ?: if (config.fallbackToOriginal) (uri.host ?: host) else return null

        val cleanInput = if (config.stripQueryAndFragment) stripQueryAndFragment(trimmed) else trimmed
        val cleanUri = runCatching { Uri.parse(cleanInput) }.getOrNull() ?: return cleanInput

        val scheme = cleanUri.scheme ?: "https"
        val normalizedPath = normalizePath(cleanUri.encodedPath ?: "", matchedRule)
        val extractedId = matchedRule?.let { extractIdByRule(host, uri, it) }

        return formatUrl(
            scheme = scheme,
            targetHost = targetHost,
            encodedPath = normalizedPath,
            extractedId = extractedId,
            template = matchedRule?.outputTemplate
        )
    }

    private fun findMatchingRule(host: String, rules: List<UrlRule>): UrlRule? {
        for (rule in rules) {
            if (host in rule.hosts) return rule
            val stripped = stripPrefixes(host, rule.stripPrefixes)
            if (stripped in rule.hosts) return rule
        }
        return null
    }

    private fun resolveTargetHost(host: String, rule: UrlRule?, config: ProxyConfig): String? {
        rule?.proxies?.firstOrNull { it.isNotBlank() }?.let { return it }
        config.proxies[host]?.firstOrNull { it.isNotBlank() }?.let { return it }

        rule?.aliasHosts?.get(host)?.let { alias ->
            config.proxies[alias]?.firstOrNull { it.isNotBlank() }?.let { return it }
        }

        val prefixes = rule?.stripPrefixes ?: listOf("www.", "mobile.")
        val stripped = stripPrefixes(host, prefixes)
        config.proxies[stripped]?.firstOrNull { it.isNotBlank() }?.let { return it }

        return null
    }

    private fun formatUrl(
        scheme: String,
        targetHost: String,
        encodedPath: String,
        extractedId: String?,
        template: String?
    ): String {
        val safePath = ensureLeadingSlash(encodedPath)
        if (template != null) {
            if (template.contains("{id}") && extractedId != null) {
                return template
                    .replace("{scheme}", scheme)
                    .replace("{target_host}", targetHost)
                    .replace("{path}", safePath)
                    .replace("{id}", extractedId)
            }
            if (!template.contains("{id}")) {
                return template
                    .replace("{scheme}", scheme)
                    .replace("{target_host}", targetHost)
                    .replace("{path}", safePath)
            }
        }
        return "$scheme://$targetHost$safePath"
    }

    private fun stripPrefixes(host: String, prefixes: List<String>): String {
        var current = host
        for (prefix in prefixes) {
            if (current.startsWith(prefix)) {
                current = current.removePrefix(prefix)
            }
        }
        return current
    }

    private fun normalizePath(encodedPath: String, rule: UrlRule?): String {
        val pattern = rule?.pathRegex
        val replacement = rule?.pathReplacement
        if (pattern != null && replacement != null) {
            val regex = Regex(pattern)
            if (regex.containsMatchIn(encodedPath)) {
                return regex.replace(encodedPath, replacement)
            }
        }
        return encodedPath
    }

    private fun extractIdByRule(host: String, uri: Uri, rule: UrlRule): String? {
        val path = uri.encodedPath ?: ""
        val segments = path.trim('/').split('/').filter { it.isNotBlank() }

        if (rule.shortHostAsId && segments.isNotEmpty() && !path.startsWith("/watch")) {
            val strippedHost = stripPrefixes(host, rule.stripPrefixes)
            if (strippedHost !in setOf("youtube.com", "m.youtube.com") && host !in rule.aliasHosts) {
                return segments.first()
            }
        }

        rule.queryParamId?.let { param ->
            if (path == "/watch") {
                uri.getQueryParameter(param)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }

        if (segments.size >= 2 && segments[0] in rule.pathIdPrefixes) {
            return segments[1]
        }

        return null
    }

    private fun ensureLeadingSlash(encodedPath: String): String {
        return if (encodedPath.isEmpty() || encodedPath.startsWith("/")) {
            encodedPath
        } else {
            "/$encodedPath"
        }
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