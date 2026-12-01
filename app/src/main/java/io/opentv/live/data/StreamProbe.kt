package io.opentv.live.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * 频道地址的轻量检测：
 * - 首包时间（TTFB）：请求 Range 前 1KB，读到第一批数据即停，既反映可播性，也几乎不耗流量。
 * - 地址族：按 DNS 解析出的第一个地址判断 IPv4 / IPv6。Java 默认优先 IPv4，与 HttpURLConnection 的选择一致。
 * 结果缓存 30 分钟；同时最多 4 路探测，避免占满带宽。
 */
object StreamProbe {

    enum class Family { V4, V6, UNKNOWN }

    enum class Level { GOOD, FAIR, BAD, UNKNOWN }

    data class ProbeResult(val ttfbMs: Long, val ok: Boolean, val checkedAt: Long)

    /** 首包时间低于此值为绿色 */
    const val GOOD_MS = 500L

    /** 首包时间低于此值为黄色，否则为红色 */
    const val FAIR_MS = 1500L

    private const val TTL_MS = 30L * 60 * 1000
    private const val FAMILY_TTL_MS = 60L * 60 * 1000
    private const val TIMEOUT_MS = 3000

    private val results = ConcurrentHashMap<String, ProbeResult>()
    private val families = ConcurrentHashMap<String, Pair<Family, Long>>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val gate = Semaphore(4)

    fun isSupported(url: String): Boolean {
        val u = url.trim().lowercase()
        return u.startsWith("http://") || u.startsWith("https://")
    }

    /** 未过期的探测结果；没有或已过期返回 null */
    fun cached(url: String): ProbeResult? =
        results[url]?.takeIf { System.currentTimeMillis() - it.checkedAt < TTL_MS }

    fun cachedFamily(url: String): Family? =
        families[url]?.takeIf { System.currentTimeMillis() - it.second < FAMILY_TTL_MS }?.first

    fun levelOf(r: ProbeResult?): Level = when {
        r == null -> Level.UNKNOWN
        !r.ok -> Level.BAD
        r.ttfbMs < GOOD_MS -> Level.GOOD
        r.ttfbMs < FAIR_MS -> Level.FAIR
        else -> Level.BAD
    }

    /**
     * 探测单个地址。非 HTTP 协议（rtp / udp 等）返回 null。
     * 同一地址并发请求时只探测一次，其余调用返回 null。
     */
    suspend fun probe(url: String): ProbeResult? = withContext(Dispatchers.IO) {
        if (!isSupported(url)) return@withContext null
        cached(url)?.let { return@withContext it }
        if (!inFlight.add(url)) return@withContext null
        try {
            gate.withPermit {
                val r = measure(url)
                results[url] = r
                r
            }
        } finally {
            inFlight.remove(url)
        }
    }

    /** 地址族：只做 DNS 解析，不发起连接 */
    suspend fun family(url: String): Family = withContext(Dispatchers.IO) {
        cachedFamily(url)?.let { return@withContext it }
        val f = resolveFamily(url)
        families[url] = Pair(f, System.currentTimeMillis())
        f
    }

    private fun resolveFamily(url: String): Family {
        return try {
            val host = URL(url).host.orEmpty()
            // 字面量 IPv6 地址形如 [2001:db8::1]
            if (host.startsWith("[") || host.contains(':')) return Family.V6
            val addr = InetAddress.getAllByName(host).firstOrNull() ?: return Family.UNKNOWN
            if (addr is Inet6Address) Family.V6 else Family.V4
        } catch (e: Exception) {
            Family.UNKNOWN
        }
    }

    private fun measure(url: String): ProbeResult {
        val now = System.currentTimeMillis()
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", Prefs.DEFAULT_UA)
            setRequestProperty("Range", "bytes=0-1023")
            setRequestProperty("Accept", "*/*")
        }
        val t0 = System.nanoTime()
        return try {
            val code = conn.responseCode
            val buf = ByteArray(1024)
            val n = conn.inputStream.use { it.read(buf) }
            val ms = (System.nanoTime() - t0) / 1_000_000
            ProbeResult(ttfbMs = ms, ok = code in 200..299 && n > 0, checkedAt = now)
        } catch (e: Exception) {
            ProbeResult(ttfbMs = TIMEOUT_MS.toLong(), ok = false, checkedAt = now)
        } finally {
            conn.disconnect()
        }
    }
}
