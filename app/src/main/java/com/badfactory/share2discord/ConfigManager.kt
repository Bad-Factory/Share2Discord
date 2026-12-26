package com.badfactory.share2discord

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class UrlRule(
    val name: String,
    val hosts: Set<String>,
    val stripPrefixes: List<String>,
    val aliasHosts: Map<String, String>,
    val proxies: List<String>,
    val pathRegex: String?,
    val pathReplacement: String?,
    val queryParamId: String?,
    val pathIdPrefixes: Set<String>,
    val shortHostAsId: Boolean,
    val outputTemplate: String?
)

data class ProxyConfig(
    val fallbackToOriginal: Boolean,
    val stripQueryAndFragment: Boolean,
    val proxies: Map<String, List<String>>,
    val rules: List<UrlRule>
)

class ConfigManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("share2discord_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val CONFIG_URL =
            "https://raw.githubusercontent.com/Bad-Factory/Share2Discord/refs/heads/main/config.json"
        private const val KEY_CACHED_JSON = "cached_config_json"
        private const val ASSET_CONFIG_FILE = "config.json"
        private const val REFRESH_TIMEOUT_MS = 1500
    }

    fun getCachedConfig(): ProxyConfig {
        val cachedJson = prefs.getString(KEY_CACHED_JSON, null)
        if (!cachedJson.isNullOrBlank()) {
            try {
                return parseJson(cachedJson)
            } catch (_: Exception) {
            }
        }

        val assetJson = loadAssetConfigJson()
        if (!assetJson.isNullOrBlank()) {
            try {
                return parseJson(assetJson)
            } catch (_: Exception) {
            }
        }

        return emptyConfig()
    }

    private fun loadAssetConfigJson(): String? {
        return try {
            appContext.assets.open(ASSET_CONFIG_FILE).bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        }
    }

    fun refreshInBackground() {
        Thread {
            try {
                val url = URL("$CONFIG_URL?t=${System.currentTimeMillis()}")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = REFRESH_TIMEOUT_MS
                    readTimeout = REFRESH_TIMEOUT_MS
                    useCaches = false
                }

                if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    parseJson(body)
                    prefs.edit().putString(KEY_CACHED_JSON, body).apply()
                }
                conn.disconnect()
            } catch (_: Exception) {
            }
        }.apply {
            isDaemon = false
            start()
        }
    }

    private fun parseJson(jsonString: String): ProxyConfig {
        val root = JSONObject(jsonString)
        val fallbackToOriginal = root.optBoolean("fallback_to_original", true)
        val stripQueryAndFragment = root.optBoolean("strip_query_and_fragment", true)

        val proxyMap = mutableMapOf<String, List<String>>()
        val proxiesObj = root.optJSONObject("proxies")
        if (proxiesObj != null) {
            val keys = proxiesObj.keys()
            while (keys.hasNext()) {
                val key = keys.next().lowercase()
                val list = readStringArray(proxiesObj.optJSONArray(key))
                if (list.isNotEmpty()) {
                    proxyMap[key] = list
                }
            }
        }

        val rules = mutableListOf<UrlRule>()
        val rulesArr = root.optJSONArray("rules")
        if (rulesArr != null) {
            for (i in 0 until rulesArr.length()) {
                val obj = rulesArr.optJSONObject(i) ?: continue
                val hosts = readStringArray(obj.optJSONArray("hosts")).map { it.lowercase() }.toSet()
                if (hosts.isEmpty()) continue

                val aliasMap = mutableMapOf<String, String>()
                val aliasObj = obj.optJSONObject("alias_hosts")
                if (aliasObj != null) {
                    val aKeys = aliasObj.keys()
                    while (aKeys.hasNext()) {
                        val k = aKeys.next()
                        val v = aliasObj.optString(k)
                        if (k.isNotBlank() && v.isNotBlank()) {
                            aliasMap[k.lowercase()] = v.lowercase()
                        }
                    }
                }

                rules.add(
                    UrlRule(
                        name = obj.optString("name", "rule_$i"),
                        hosts = hosts,
                        stripPrefixes = readStringArray(obj.optJSONArray("strip_prefixes")),
                        aliasHosts = aliasMap,
                        proxies = readStringArray(obj.optJSONArray("proxies")),
                        pathRegex = obj.optString("path_regex").takeIf { it.isNotBlank() },
                        pathReplacement = obj.optString("path_replacement").takeIf { it.isNotBlank() },
                        queryParamId = obj.optString("query_param_id").takeIf { it.isNotBlank() },
                        pathIdPrefixes = readStringArray(obj.optJSONArray("path_id_prefixes")).toSet(),
                        shortHostAsId = obj.optBoolean("short_host_as_id", false),
                        outputTemplate = obj.optString("output_template").takeIf { it.isNotBlank() }
                    )
                )
            }
        }

        return ProxyConfig(
            fallbackToOriginal = fallbackToOriginal,
            stripQueryAndFragment = stripQueryAndFragment,
            proxies = proxyMap,
            rules = rules
        )
    }

    private fun readStringArray(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val v = arr.optString(i)
            if (v.isNotEmpty()) out.add(v)
        }
        return out
    }

    private fun emptyConfig() = ProxyConfig(
        fallbackToOriginal = true,
        stripQueryAndFragment = true,
        proxies = emptyMap(),
        rules = emptyList()
    )
}