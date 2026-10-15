package com.cloudchat.utils

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class DynamicUrlInfo(
    val type: String, // "302" or "txt"
    val target: String
)

object DynamicUrlResolver {
    private const val TAG = "DynamicUrlResolver"
    private const val CACHE_TTL_MS = 60 * 1000L // 60秒缓存

    private data class CacheEntry(val resolvedUrl: String, val expireAt: Long)
    private val cache = ConcurrentHashMap<String, CacheEntry>()

    private val dohClient: OkHttpClient by lazy {
        NetworkUtils.getUnsafeOkHttpClient()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    private val noRedirectClient: OkHttpClient by lazy {
        NetworkUtils.getUnsafeOkHttpClient()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    private val followRedirectClient: OkHttpClient by lazy {
        NetworkUtils.getUnsafeOkHttpClient()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    fun clearCache() {
        cache.clear()
        Log.d(TAG, "Dynamic URL cache cleared")
    }

    /**
     * 判断是否为动态 URL (302: 或 txt:)
     */
    fun isDynamicUrl(rawUrl: String?): Boolean {
        return parseDynamicUrlPrefix(rawUrl) != null
    }

    /**
     * 规范化动态协议前缀（处理中文冒号、大小写与多余空格）
     * 302: -> type "302"
     * txt: -> type "txt"
     */
    fun parseDynamicUrlPrefix(rawUrl: String?): DynamicUrlInfo? {
        if (rawUrl.isNullOrBlank()) return null
        val trimmed = rawUrl.trim()
        val normalized = trimmed.replace(Regex("^(302|txt)[：:]\\s*", RegexOption.IGNORE_CASE)) { matchResult ->
            "${matchResult.groupValues[1].lowercase()}:"
        }
        val lower = normalized.lowercase()
        return when {
            lower.startsWith("302:") -> {
                DynamicUrlInfo("302", normalized.substring(4).trim())
            }
            lower.startsWith("txt:") -> {
                DynamicUrlInfo("txt", normalized.substring(4).trim())
            }
            else -> null
        }
    }

    /**
     * 确保带有 http:// 或 https:// 协议头，默认补全 http://
     */
    fun normalizeHttpProtocol(url: String): String {
        var trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed = "http://$trimmed"
        }
        return trimmed
    }

    private data class DohEndpoint(val name: String, val urlTemplate: String)

    /**
     * 高可用并发 DoH (DNS over HTTPS) 竞速解析 DNS TXT 记录
     * 优先并发国内主流公共 DNS: 阿里公共 DNS 与 腾讯 DNSPod；备用：Cloudflare
     */
    suspend fun resolveTxtDnsRecord(domain: String): String = withContext(Dispatchers.IO) {
        val cleanDomain = domain.trim()
            .replace(Regex("^https?://", RegexOption.IGNORE_CASE), "")
            .split('/')[0]
            .split('?')[0]
            .split('#')[0]

        if (cleanDomain.isBlank()) {
            throw IOException("无效的解析域名: $domain")
        }

        val endpoints = listOf(
            DohEndpoint("AliDNS (223.5.5.5)", "https://223.5.5.5/resolve?name=%s&type=TXT"),
            DohEndpoint("AliDNS (dns.alidns.com)", "https://dns.alidns.com/resolve?name=%s&type=TXT"),
            DohEndpoint("Tencent DNSPod (1.12.12.12)", "https://1.12.12.12/resolve?name=%s&type=TXT"),
            DohEndpoint("Tencent DNSPod (doh.pub)", "https://doh.pub/resolve?name=%s&type=TXT"),
            DohEndpoint("Cloudflare (1.1.1.1)", "https://1.1.1.1/dns-query?name=%s&type=TXT"),
            DohEndpoint("Cloudflare (cloudflare-dns.com)", "https://cloudflare-dns.com/dns-query?name=%s&type=TXT")
        )

        val channel = Channel<String>(Channel.CONFLATED)
        val jobs = endpoints.map { ep ->
            launch {
                try {
                    val queryUrl = String.format(ep.urlTemplate, cleanDomain)
                    val request = Request.Builder()
                        .url(queryUrl)
                        .header("Accept", "application/dns-json")
                        .get()
                        .build()

                    val response = dohClient.newCall(request).execute()
                    response.use { res ->
                        if (!res.isSuccessful) return@launch
                        val body = res.body?.string() ?: return@launch
                        val json = JSONObject(body)
                        val answers = json.optJSONArray("Answer") ?: return@launch
                        for (i in 0 until answers.length()) {
                            val obj = answers.optJSONObject(i) ?: continue
                            val type = obj.optInt("type")
                            if (type == 16) { // TXT 记录
                                var data = obj.optString("data", "").trim()
                                if (data.startsWith("\"") && data.endsWith("\"") && data.length >= 2) {
                                    data = data.substring(1, data.length - 1).trim()
                                }
                                if (data.isNotBlank()) {
                                    Log.d(TAG, "[DoH TXT Success] 节点 ${ep.name} 竞速成功解析 $cleanDomain: $data")
                                    channel.trySend(data)
                                    return@launch
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    // 节点失败，等待其他节点竞速
                }
            }
        }

        val fastestResult = withTimeoutOrNull(8000L) {
            channel.receive()
        }
        jobs.forEach { it.cancel() }

        if (fastestResult != null) {
            return@withContext normalizeHttpProtocol(fastestResult)
        }
        throw IOException("TXT 记录解析失败 ($cleanDomain): 所有 DoH 节点均未响应或无有效 TXT 记录")
    }

    private fun isValidAddressBody(text: String): Boolean {
        val t = text.trim()
        if (t.isBlank() || t.length > 512 || t.contains("<html", ignoreCase = true) || t.contains("<body", ignoreCase = true)) {
            return false
        }
        return t.startsWith("http://", ignoreCase = true) ||
               t.startsWith("https://", ignoreCase = true) ||
               Regex("^[a-zA-Z0-9.-]+(:\\d+)?(/.*)?$").matches(t)
    }

    /**
     * 获取 302/307 重定向或内容文本真实地址
     */
    suspend fun resolve302RedirectUrl(targetUrl: String): String = withContext(Dispatchers.IO) {
        val initialUrl = normalizeHttpProtocol(targetUrl)
        Log.d(TAG, "[302 Resolve] 开始从 $initialUrl 获取真实地址...")

        // 尝试 1：优先不跟随重定向抓取 Location
        try {
            val req = Request.Builder().url(initialUrl).get().build()
            val res = noRedirectClient.newCall(req).execute()
            res.use { response ->
                val location = response.header("Location") ?: response.header("location")
                if (!location.isNullOrBlank()) {
                    var finalUrl = location.trim()
                    if (finalUrl.startsWith("/")) {
                        val uri = URI(initialUrl)
                        val portPart = if (uri.port > 0) ":${uri.port}" else ""
                        finalUrl = "${uri.scheme}://${uri.host}$portPart$finalUrl"
                    }
                    finalUrl = normalizeHttpProtocol(finalUrl)
                    Log.d(TAG, "[302 Resolve] 成功捕获重定向 Location: $finalUrl")
                    return@withContext finalUrl
                }
                if (response.isSuccessful) {
                    val body = response.body?.string()?.trim() ?: ""
                    if (isValidAddressBody(body)) {
                        val finalUrl = normalizeHttpProtocol(body)
                        Log.d(TAG, "[302 Resolve] 从响应 Body 获取真实地址: $finalUrl")
                        return@withContext finalUrl
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "[302 Resolve Manual Warning] ${e.message}，尝试跟随重定向...")
        }

        // 尝试 2：跟随重定向，读取生效 URL 或内容
        try {
            val req = Request.Builder().url(initialUrl).get().build()
            val res = followRedirectClient.newCall(req).execute()
            res.use { response ->
                val finalResUrl = response.request.url.toString()
                if (finalResUrl.isNotBlank() && finalResUrl != initialUrl) {
                    val finalUrl = normalizeHttpProtocol(finalResUrl)
                    Log.d(TAG, "[302 Resolve] 跟随重定向生效 URL: $finalUrl")
                    return@withContext finalUrl
                }
                val body = response.body?.string()?.trim() ?: ""
                if (isValidAddressBody(body)) {
                    val finalUrl = normalizeHttpProtocol(body)
                    Log.d(TAG, "[302 Resolve] 跟随重定向从 Body 获取真实地址: $finalUrl")
                    return@withContext finalUrl
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "[302 Resolve Follow Error] ${e.message}")
        }

        initialUrl
    }

    /**
     * 综合解析动态 WebDAV URL：
     * 若为 302:... 则动态获取真实跳转地址
     * 若为 txt:... 则通过 DoH 并发竞速解析 TXT 记录
     * 常规地址则原样返回
     */
    suspend fun resolveUrl(rawUrl: String?, forceRefresh: Boolean = false): String {
        if (rawUrl.isNullOrBlank()) return rawUrl ?: ""
        val trimmed = rawUrl.trim()
        val parsed = parseDynamicUrlPrefix(trimmed) ?: return trimmed

        val cacheKey = "${parsed.type}:${parsed.target}"
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val cached = cache[cacheKey]
            if (cached != null && cached.expireAt > now && cached.resolvedUrl.isNotBlank()) {
                return cached.resolvedUrl
            }
        }

        val resolvedUrl = when (parsed.type) {
            "302" -> resolve302RedirectUrl(parsed.target)
            "txt" -> resolveTxtDnsRecord(parsed.target)
            else -> trimmed
        }

        if (resolvedUrl.isNotBlank()) {
            cache[cacheKey] = CacheEntry(resolvedUrl, now + CACHE_TTL_MS)
            Log.d(TAG, "[Dynamic URL Resolved] $trimmed -> $resolvedUrl")
            return resolvedUrl
        }

        return trimmed
    }
}
