package local.vkprototype.ytmusic

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import local.vkprototype.vkweb.offlineUrl
import org.json.JSONObject
import java.io.*
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/** HYDRA has its own per-network profile history, and never handles other services. */
internal object HydraTransport {
    private val hosts = setOf("www.youtube.com", "youtubei.googleapis.com", "googlevideo.com")
    private class Window {
        var bytes = 128L * 1024
        private var successes = 0
        private var fast = 0
        @Synchronized fun size() = bytes
        @Synchronized fun exploration() = fast >= 3 && successes > 0 && successes % 8 == 0
        @Synchronized fun success(count: Long, ms: Long, attempts: Int) {
            if (count < 64 * 1024) return
            successes++
            if (ms < 400 && attempts == 1) { fast++; bytes = minOf(512L * 1024, bytes * 2) }
            else {
                fast = 0
                if (ms > 1800 || attempts > 1) bytes = maxOf(64L * 1024, bytes / 2)
            }
        }
        @Synchronized fun failure() { fast = 0; bytes = maxOf(64L * 1024, bytes / 2) }
    }
    private val windows = ConcurrentHashMap<Long, Window>()
    fun partBytes(context: Context): Long {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        return cm.activeNetwork?.let { windows.computeIfAbsent(it.networkHandle) { Window() }.size() } ?: 128L * 1024
    }

    /** Per-network salted local key; no raw network identifiers are written to reports. */
    @Synchronized private fun stateFile(context: Context, cm: ConnectivityManager, network: android.net.Network): File {
        val prefs = context.getSharedPreferences("hydra-private", Context.MODE_PRIVATE)
        val salt = prefs.getString("salt", null) ?: java.util.UUID.randomUUID().toString().also {
            prefs.edit().putString("salt", it).commit()
        }
        val lp = cm.getLinkProperties(network)
        val caps = cm.getNetworkCapabilities(network)
        val cellular = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val wifi = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
        val operator = if (cellular) runCatching { context.getSystemService(android.telephony.TelephonyManager::class.java).networkOperator }.getOrNull().orEmpty() else ""
        // Routes and DNS are used instead of location permission/SSID. A collision still gets revalidated.
        val local = "$salt|$cellular|$wifi|$operator|${lp?.interfaceName}|${lp?.dnsServers}|${lp?.routes}"
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(local.toByteArray(Charsets.UTF_8))
        val key = hash.take(12).joinToString("") { "%02x".format(it.toInt() and 255) }
        return File(context.filesDir, "hydra-x-$key.json")
    }


    fun isMedia(uri: URI) = offlineUrl(uri.toString(), setOf("googlevideo.com")) != null
    fun allowed(uri: URI) = offlineUrl(uri.toString(), hosts) != null &&
        (uri.host == "www.youtube.com" || uri.host == "youtubei.googleapis.com" || isMedia(uri))

    @Suppress("DEPRECATION")
    fun vpnActive(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        // The normal network stack is used whenever Android exposes a VPN.
        val networks = listOfNotNull(cm.activeNetwork) + cm.allNetworks.toList()
        return networks.any { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true }
    }
    fun shouldUseHydra(vpn: Boolean, nativeAvailable: Boolean): Boolean = !vpn && nativeAvailable
    fun connection(context: Context, uri: URI): HttpURLConnection {
        if (!allowed(uri)) throw IOException("HYDRA host not allowed")
        val binary = File(context.applicationInfo.nativeLibraryDir, "libhydra_transport.so")
        // Non-ARM64 builds retain direct HTTPS, VK and Yandex never enter here.
        if (!shouldUseHydra(vpnActive(context), binary.canExecute())) { Log.i("HydraTransport", "YouTube uses standard HTTPS"); return uri.toURL().openConnection() as HttpURLConnection }
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = cm.activeNetwork ?: throw IOException("No active network")
        val dns = cm.getLinkProperties(network)?.dnsServers.orEmpty().mapNotNull { it.hostAddress }
        val window = if (isMedia(uri)) windows.computeIfAbsent(network.networkHandle) { Window() } else null
        return Connection(uri, binary, cm, network, dns, stateFile(context, cm, network), window)
    }

    private class Connection(uri: URI, private val binary: File, private val cm: ConnectivityManager,
        private val network: android.net.Network, private val dns: List<String>, private val state: File, private val window: Window?) :
        HttpURLConnection(uri.toURL()) {
        private val requestHeaders = linkedMapOf<String, String>()
        private val body = ByteArrayOutputStream()
        private var process: Process? = null
        private var input: BufferedInputStream? = null
        private var headers: Map<String, List<String>> = emptyMap()
        private var code = -1
        override fun setRequestProperty(name: String, value: String) { check(!connected); requestHeaders[name] = value }
        override fun getRequestProperty(name: String) = requestHeaders.entries.firstOrNull { it.key.equals(name, true) }?.value
        override fun getOutputStream(): OutputStream = body
        override fun connect() {
            if (connected) return
            try {
                val p = ProcessBuilder(binary.absolutePath).redirectError(File("/dev/null")).start()
                process = p
                // Android's resolver is aware of the real network (including IPv6-only/DNS64 mobile networks).
                val addresses = runCatching { network.getAllByName(url.host).mapNotNull { it.hostAddress } }.getOrDefault(emptyList())
                if (cm.activeNetwork != network) throw IOException("YouTube network changed")
                val request = JSONObject().put("URL", url.toString()).put("Method", requestMethod)
                    .put("DNSs", org.json.JSONArray(dns)).put("Addresses", org.json.JSONArray(addresses))
                    .put("State", state.absolutePath).put("Explore", window?.exploration() == true)
                    .put("Body", Base64.encodeToString(body.toByteArray(), Base64.NO_WRAP))
                    .put("Headers", JSONObject(requestHeaders))
                p.outputStream.use { it.write(request.toString().toByteArray(Charsets.UTF_8)) }
                val bytes = BufferedInputStream(p.inputStream).also { input = it }
                val line = ByteArrayOutputStream()
                while (true) {
                    val b = bytes.read()
                    if (b == -1 || line.size() >= 128 * 1024) throw IOException("HYDRA response missing")
                    if (b == 10) break
                    line.write(b)
                }
                val response = JSONObject(line.toString("UTF-8"))
                code = response.optInt("Status", -1)
                if (code !in 100..599) throw IOException("HYDRA network unavailable")
                val finalUri = URI(response.getString("URL"))
                if (!allowed(finalUri) || isMedia(url.toURI()) != isMedia(finalUri)) throw IOException("HYDRA redirect not allowed")
                url = finalUri.toURL()
                val map = response.optJSONObject("Headers") ?: JSONObject()
                headers = map.keys().asSequence().associateWith { name ->
                    val values = map.getJSONArray(name)
                    (0 until values.length()).map(values::getString)
                }
                if (code == 206 && response.optBoolean("Verified")) window?.success(response.optLong("ResponseBytes"), response.optLong("BodyMs"), response.optInt("Attempts",1))
                Log.i("HydraTransport", "YouTube ${if (isMedia(finalUri)) "media" else "API"} ${response.optString("Profile")} ${response.optString("Protocol")} HTTP $code attempts=${response.optInt("Attempts")} verified=${response.optBoolean("Verified")} bytes=${response.optLong("ResponseBytes")}")
                connected = true
            } catch (e: Exception) {
                window?.failure()
                Log.w("HydraTransport", "YouTube request failed: "+e.javaClass.simpleName)
                disconnect()
                if (e is IOException) throw e
                throw IOException("HYDRA response invalid", e)
            }
        }
        override fun getResponseCode(): Int { connect(); return code }
        override fun getHeaderFields(): Map<String, List<String>> { connect(); return headers }
        override fun getHeaderField(name: String?): String? = headerFields.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()
        override fun getInputStream(): InputStream { connect(); if (code >= 400) throw IOException("YouTube HTTP $code"); return checkNotNull(input) }
        override fun usingProxy() = false
        override fun disconnect() { runCatching { input?.close() }; input = null; process?.destroy(); process = null; connected = false }
    }
}

/** Media3 and offline copying share this upstream; every received range is validated. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class HydraMediaSource(private val context: Context, private val userAgent: String, private val picture: Boolean) :
    BaseDataSource(true) {
    private var connection: HttpURLConnection? = null
    private var input: InputStream? = null
    private var remaining = 0L
    private var opened = false
    private var uri: Uri? = null
    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        try {
            var next = URI(dataSpec.uri.toString())
            if (!HydraTransport.isMedia(next)) throw IOException("Unexpected YouTube media host")
            repeat(4) {
                val c = HydraTransport.connection(context, next)
                connection = c
                c.instanceFollowRedirects = false
                c.connectTimeout = 8_000
                c.readTimeout = 15_000
                c.setRequestProperty("User-Agent", userAgent)
                c.setRequestProperty("Accept-Encoding", "identity")
                val range = if (dataSpec.length == C.LENGTH_UNSET.toLong()) "bytes=${dataSpec.position}-"
                    else "bytes=${dataSpec.position}-${dataSpec.position + dataSpec.length - 1}"
                c.setRequestProperty("Range", range)
                val code = c.responseCode
                if (code in 300..399) {
                    next = c.getHeaderField("Location")?.let { next.resolve(it) }?.takeIf(HydraTransport::isMedia)
                        ?: throw IOException("Unexpected YouTube redirect")
                    c.disconnect(); connection = null; return@repeat
                }
                val type = c.contentType?.substringBefore(';').orEmpty()
                if (!(type.startsWith("audio/") || type == "application/octet-stream" || picture && type.startsWith("video/")))
                    throw IOException("Unexpected YouTube media type")
                val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(c.getHeaderField("Content-Range").orEmpty())
                if (code != 206 || match == null) throw IOException("YouTube range unavailable (HTTP $code)")
                val (start, end, total) = match.destructured
                val first = start.toLong(); val last = end.toLong(); val size = total.toLong()
                if (first != dataSpec.position || last < first || last >= size ||
                    dataSpec.length != C.LENGTH_UNSET.toLong() && last - first + 1 != minOf(dataSpec.length, size - first))
                    throw IOException("Wrong YouTube byte range")
                remaining = last - first + 1
                val declared = c.contentLengthLong
                if (declared >= 0 && declared != remaining) throw IOException("Wrong YouTube media length")
                input = c.inputStream
                uri = Uri.parse(c.url.toString())
                opened = true; transferStarted(dataSpec)
                return remaining
            }
            throw IOException("Too many YouTube redirects")
        } catch (e: Exception) {
            close(); if (e is IOException) throw e; throw IOException("YouTube network unavailable", e)
        }
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val count = checkNotNull(input).read(buffer, offset, minOf(length.toLong(), remaining).toInt())
        if (count < 0) throw IOException("YouTube range truncated")
        remaining -= count; bytesTransferred(count); return count
    }
    override fun getUri(): Uri? = uri
    override fun getResponseHeaders(): Map<String, List<String>> = connection?.headerFields.orEmpty()
    override fun close() {
        runCatching { input?.close() }; input = null; connection?.disconnect(); connection = null; uri = null
        if (opened) { opened = false; transferEnded() }
    }
}
