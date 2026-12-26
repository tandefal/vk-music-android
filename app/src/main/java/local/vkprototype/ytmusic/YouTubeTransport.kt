package local.vkprototype.ytmusic

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import local.vkprototype.vkweb.offlineUrl
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.*
import java.net.*
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

internal class YouTubeConfigurationUnavailable(cause: Throwable? = null) : IOException(MESSAGE, cause) {
    companion object {
        const val MESSAGE = "Не удалось подобрать подходящую конфигурацию YouTube. Попробуйте ещё раз или обновите конфигурации."
        fun inChain(error: Throwable): Boolean = generateSequence(error) { it.cause }.any { it is YouTubeConfigurationUnavailable }
    }
}

/** A playback owns its progress; an old track or a background download cannot replace it. */
internal class YouTubeConnectionProgress {
    val attempt = mutableStateOf<String?>(null)
    fun checking(index: Int, total: Int) { attempt.value = "Подбираем подключение YouTube… Попытка $index из $total" }
    fun clear() { attempt.value = null }
}

/** Only YouTube uses the embedded ByeDPI. No VpnService or global proxy is installed. */
internal object YouTubeTransport {
    private val hosts = setOf("www.youtube.com", "youtubei.googleapis.com", "googlevideo.com")
    private const val TAG = "YouTubeTransport"
    private const val MAX_MEDIA = 512 * 1024
    private const val MAX_API = 8 * 1024 * 1024
    private class Window {
        var bytes = 128L * 1024
        @Synchronized fun size() = bytes
        @Synchronized fun success(count: Long, ms: Long, attempts: Int) {
            if (count < 64 * 1024) return
            if (ms < 400 && attempts == 1) bytes = minOf(512L * 1024, bytes * 2)
            else if (ms > 1800 || attempts > 1) bytes = maxOf(64L * 1024, bytes / 2)
        }
        @Synchronized fun failure() { bytes = maxOf(64L * 1024, bytes / 2) }
    }
    private val windows = ConcurrentHashMap<Long, Window>()
    fun partBytes(context: Context): Long {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        return cm.activeNetwork?.let { windows.computeIfAbsent(it.networkHandle) { Window() }.size() } ?: 128L * 1024
    }
    fun isMedia(uri: URI) = offlineUrl(uri.toString(), setOf("googlevideo.com")) != null
    fun allowed(uri: URI) = offlineUrl(uri.toString(), hosts) != null &&
        (uri.host == "www.youtube.com" || uri.host == "youtubei.googleapis.com" || isMedia(uri))
    /** Android returns the default network for this app/UID, not a VPN in another space. */
    private fun activeVpn(cm: ConnectivityManager): Boolean =
        cm.activeNetwork?.let { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) } == true
    fun vpnActive(context: Context) = activeVpn(context.getSystemService(ConnectivityManager::class.java))
    fun shouldUseByeDpi(vpn: Boolean, nativeAvailable: Boolean): Boolean = !vpn && nativeAvailable

    @Synchronized private fun key(context: Context, cm: ConnectivityManager, network: android.net.Network, media: Boolean): String {
        val prefs = context.getSharedPreferences("youtube-strategy-history", Context.MODE_PRIVATE)
        val salt = prefs.getString("local_salt", null) ?: java.util.UUID.randomUUID().toString().also {
            prefs.edit().putString("local_salt", it).commit()
        }
        val lp = cm.getLinkProperties(network)
        val caps = cm.getNetworkCapabilities(network)
        val cellular = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val wifi = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
        val operator = if (cellular) runCatching { context.getSystemService(android.telephony.TelephonyManager::class.java).networkOperator }.getOrNull().orEmpty() else ""
        val fingerprint = "$salt|$cellular|$wifi|$operator|${lp?.interfaceName}|${lp?.dnsServers}|${lp?.routes}|$media"
        return java.security.MessageDigest.getInstance("SHA-256").digest(fingerprint.toByteArray()).take(12).joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    internal fun strategyOrder(options: List<ByeDpiConfigs.Strategy>, winner: String?, cursor: Int): List<ByeDpiConfigs.Strategy> {
        if (options.isEmpty()) return emptyList()
        val index = Math.floorMod(cursor, options.size)
        val rotated = options.drop(index) + options.take(index)
        return listOfNotNull(options.firstOrNull { it.id == winner }) + rotated.filterNot { it.id == winner }
    }

    /** Rotation across the downloaded list; remember only a profile which delivered the requested bytes. */
    private class Selection(context: Context, private val key: String, private val options: List<ByeDpiConfigs.Strategy>) {
        private val prefs = context.getSharedPreferences("youtube-strategy-history", Context.MODE_PRIVATE)
        fun order(preferred: String? = null): List<ByeDpiConfigs.Strategy> = strategyOrder(options,prefs.getString("$key-winner",preferred),prefs.getInt("$key-index",0))
        fun failure(s: ByeDpiConfigs.Strategy) {
            val edit = prefs.edit().putInt("$key-index", (options.indexOf(s)+1).coerceAtLeast(0))
            if (prefs.getString("$key-winner", null) == s.id) edit.remove("$key-winner")
            edit.apply()
        }
        // A successful profile remains preferred on the same connection type and network.
        fun success(s: ByeDpiConfigs.Strategy) { prefs.edit().putString("$key-winner", s.id).apply() }
    }

    // The blocking API client performs all of one request on its IO thread.
    private val apiProgress = ThreadLocal<YouTubeConnectionProgress?>()
    fun <T> withProgress(progress: YouTubeConnectionProgress?, block: () -> T): T {
        val old = apiProgress.get()
        apiProgress.set(progress)
        return try { block() } finally { apiProgress.set(old) }
    }

    fun connection(context: Context, uri: URI, progress: YouTubeConnectionProgress? = apiProgress.get()): HttpURLConnection {
        if (!allowed(uri)) throw IOException("YouTube host not allowed")
        val binary = File(context.applicationInfo.nativeLibraryDir, "libbyedpi.so")
        val cm = context.getSystemService(ConnectivityManager::class.java)
        if (!shouldUseByeDpi(activeVpn(cm), binary.canExecute())) {
            Log.i(TAG, "YouTube standard HTTPS")
            return uri.toURL().openConnection() as HttpURLConnection
        }
        val network = cm.activeNetwork ?: throw IOException("No active network")
        val media = isMedia(uri)
        val selection = Selection(context, key(context,cm,network,media), ByeDpiConfigs.strategies(context))
        val window = if (media) windows.computeIfAbsent(network.networkHandle) { Window() } else null
        return Connection(uri, binary,cm,network,selection,window,progress)
    }

    /** A short-lived loopback-only process on a random port; never uses a system proxy. */
    internal class LocalProxy(private val process: Process, val endpoint: InetSocketAddress) : Closeable {
        override fun close() {
            process.destroy()
            runCatching { if (!process.waitFor(150,TimeUnit.MILLISECONDS)) process.destroyForcibly() }
        }
    }

    private fun startProxy(binary: File, profile: ByeDpiConfigs.Strategy, host: String, login: Boolean = false): LocalProxy {
        val loop = InetAddress.getByName("127.0.0.1")
        if (!allowed(URI("https://$host/"))) throw IOException("Invalid proxy destination")
        val port = ServerSocket().use { reserve -> reserve.bind(InetSocketAddress(loop,0)); reserve.localPort }
        val cmd = mutableListOf(binary.absolutePath,"-i","127.0.0.1","-p",port.toString(),"-c",if (login) "64" else "2","-N","-U")
        cmd += profile.args.map { if (it == "{sni}") (if (login) "www.google.com" else host) else it }
        val process = ProcessBuilder(cmd).redirectOutput(File("/dev/null")).redirectError(File("/dev/null")).start()
        val proxy = LocalProxy(process, InetSocketAddress(loop,port))
        try {
            val limit = SystemClock.elapsedRealtime()+800
            do {
                if (!process.isAlive) throw IOException("ByeDPI profile unsupported")
                try {
                    Socket().use { it.connect(proxy.endpoint,100) }
                    if (process.isAlive) return proxy
                } catch (_: IOException) { Thread.sleep(25) }
            } while (SystemClock.elapsedRealtime()<limit)
            throw IOException("ByeDPI startup timed out")
        } catch (e: Exception) { proxy.close(); throw IOException("Local proxy unavailable",e) }
    }

    // WebView's reverse bypass list must match exact domains and their subdomains, never unrelated hosts.
    internal val loginProxyRules = YouTubeLoginTunnel.domains
        .flatMap { listOf(it, "*.$it") }

    /** A sign-in needs one SOCKS process for the whole interactive session, unlike individual API requests. */
    suspend fun loginProxy(context: Context, progress: YouTubeConnectionProgress): YouTubeLoginTunnel? {
        val binary = File(context.applicationInfo.nativeLibraryDir, "libbyedpi.so")
        val cm = context.getSystemService(ConnectivityManager::class.java)
        if (!shouldUseByeDpi(activeVpn(cm), binary.canExecute())) return null
        val network = cm.activeNetwork ?: throw IOException("No active network")
        val options = ByeDpiConfigs.strategies(context)
        val networkKey = key(context, cm, network, false)
        val selection = Selection(context, "$networkKey-login", options)
        val preferred = Selection(context, networkKey, options).order().firstOrNull()?.id
        val order = selection.order(preferred).take(6)
        val deadline = SystemClock.elapsedRealtime() + 40_000
        try {
            for ((index, profile) in order.withIndex()) {
                coroutineContext.ensureActive()
                if (activeVpn(cm) || cm.activeNetwork != network) throw IOException("YouTube network changed")
                if (SystemClock.elapsedRealtime() >= deadline) break
                progress.checking(index + 1, order.size)
                var local: LocalProxy? = null
                var tunnel: YouTubeLoginTunnel? = null
                var client: OkHttpClient? = null
                var keep = false
                try {
                    local = startProxy(binary, profile, "www.youtube.com", login = true)
                    tunnel = YouTubeLoginTunnel(network, local)
                    val probe = OkHttpClient.Builder().proxy(Proxy(Proxy.Type.HTTP, tunnel.endpoint))
                        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                        .connectTimeout(4, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).build()
                    client = probe
                    fun opens(url: String, label: String): Boolean =
                        probe.newCall(Request.Builder().url(url).build()).execute().use {
                            Log.i(TAG, "YouTube login probe $label HTTP " + it.code)
                            // A verified Google TLS response proves reachability, even if an unauthenticated probe is refused.
                            it.code in 200..499
                        }
                    // The remembered API strategy is preferred. Do not block Google's sign-in form on
                    // a separate YouTube health check: the final redirect is handled by the real WebView.
                    if (!opens(YOUTUBE_LOGIN_URL, "account")) throw IOException("Sign-in endpoint unavailable")
                    coroutineContext.ensureActive()
                    if (activeVpn(cm) || cm.activeNetwork != network) throw IOException("YouTube network changed")
                    selection.success(profile)
                    keep = true
                    return tunnel
                } catch (e: IOException) {
                    Log.i(TAG, "YouTube login probe failed: " + e.javaClass.simpleName)
                    selection.failure(profile)
                } finally {
                    client?.connectionPool?.evictAll()
                    client?.dispatcher?.executorService?.shutdown()
                    if (!keep) { if (tunnel != null) tunnel.close() else local?.close() }
                }
            }
            throw YouTubeConfigurationUnavailable()
        } finally { progress.clear() }
    }

    /** OkHttp resolves using Android's actual network and gives the SOCKS socket a numeric address;
     * TLS is still established and verified against the original YouTube hostname. */
    private class SocksFactory(endpoint: InetSocketAddress) : SocketFactory() {
        private val proxy = Proxy(Proxy.Type.SOCKS,endpoint)
        override fun createSocket(): Socket = Socket(proxy)
        override fun createSocket(host: String,port: Int): Socket = createSocket().apply { connect(InetSocketAddress(host,port)) }
        override fun createSocket(host: String,port: Int,local: InetAddress,localPort: Int): Socket =
            createSocket().apply { bind(InetSocketAddress(local,localPort)); connect(InetSocketAddress(host,port)) }
        override fun createSocket(host: InetAddress,port: Int): Socket = createSocket().apply { connect(InetSocketAddress(host,port)) }
        override fun createSocket(host: InetAddress,port: Int,local: InetAddress,localPort: Int): Socket =
            createSocket().apply { bind(InetSocketAddress(local,localPort)); connect(InetSocketAddress(host,port)) }
    }

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val out=ByteArrayOutputStream(minOf(limit,32*1024))
        val buf=ByteArray(8192)
        input.use { stream ->
            while (true) {
                val n=stream.read(buf)
                if (n<0) break
                if (out.size()+n>limit) throw IOException("YouTube response too large")
                out.write(buf,0,n)
            }
        }
        return out.toByteArray()
    }
    internal fun mediaLength(range: String?, contentRange: String?, mime: String?): Int? {
        val requested = Regex("bytes=(\\d+)-(\\d+)").matchEntire(range.orEmpty()) ?: return null
        val received = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(contentRange.orEmpty()) ?: return null
        val (a,b) = requested.destructured
        val (f,l,n) = received.destructured
        val start = a.toLongOrNull() ?: return null; val end = b.toLongOrNull() ?: return null
        val first=f.toLongOrNull() ?: return null; val last=l.toLongOrNull() ?: return null; val total=n.toLongOrNull() ?: return null
        val type=mime?.substringBefore(';').orEmpty()
        if (!type.startsWith("audio/")&&!type.startsWith("video/")&&type!="application/octet-stream") return null
        if (start> end || end-start>=MAX_MEDIA || start!=first || total<=start || last!=minOf(end,total-1)) return null
        return (last-first+1).toInt().takeIf { it in 1..MAX_MEDIA }
    }
    private fun capture(resp: Response, range: String?, media: Boolean): ByteArray {
        if (resp.code in 300..499) return ByteArray(0)
        if (!resp.isSuccessful) throw IOException("YouTube HTTP ${resp.code}")
        val body=resp.body
        if (!media) return readBounded(body.byteStream(),MAX_API)
        if (resp.code!=206) throw IOException("YouTube range refused")
        val want=mediaLength(range,resp.header("Content-Range"),resp.header("Content-Type")) ?: throw IOException("YouTube range invalid")
        val encoding=resp.header("Content-Encoding")
        if (encoding!=null&&!encoding.equals("identity",true)) throw IOException("Unexpected media encoding")
        if (body.contentLength()>=0&&body.contentLength()!=want.toLong()) throw IOException("YouTube range length differs")
        return readBounded(body.byteStream(),want).also { if(it.size!=want)throw IOException("YouTube range truncated") }
    }

    private class Connection(uri: URI, private val binary: File, private val cm: ConnectivityManager,
        private val network: android.net.Network, private val selection: Selection, private val window: Window?, private val progress: YouTubeConnectionProgress?) : HttpURLConnection(uri.toURL()) {
        private val requestHeaders=linkedMapOf<String,String>()
        private val requestBody=ByteArrayOutputStream()
        private var headers: Map<String,List<String>> = emptyMap()
        private var input: ByteArrayInputStream?=null
        private var code=-1
        override fun setRequestProperty(name:String,value:String){check(!connected);requestHeaders[name]=value}
        override fun getRequestProperty(name:String)=requestHeaders.entries.firstOrNull{it.key.equals(name,true)}?.value
        override fun getOutputStream():OutputStream=requestBody
        override fun connect(){
            if(connected)return
            val media=window!=null
            val range=getRequestProperty("Range")
            if(media&&(requestMethod!="GET"||getRequestProperty("Cookie")!=null||getRequestProperty("Authorization")!=null))throw IOException("Invalid media request")
            try { selectConnection(media, range) } finally { progress?.clear() }
        }
        private fun selectConnection(media: Boolean, range: String?) {
            val deadline=SystemClock.elapsedRealtime()+30000
            val order=selection.order().take(if(media)6 else 3)
            var last: IOException?=null
            for((index,profile) in order.withIndex()){
                if(activeVpn(cm)||cm.activeNetwork!=network)throw IOException("YouTube network changed")
                val remaining=deadline-SystemClock.elapsedRealtime()
                if(remaining<500)break
                progress?.checking(index+1, order.size)
                val began=SystemClock.elapsedRealtime()
                var client:OkHttpClient?=null
                try{
                    startProxy(binary,profile,url.host).use { local ->
                        client=OkHttpClient.Builder().proxy(Proxy.NO_PROXY).socketFactory(SocksFactory(local.endpoint))
                            .dns(Dns { name -> network.getAllByName(name).toList().ifEmpty { throw UnknownHostException(name) } })
                            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                            .connectionPool(ConnectionPool(0,1,TimeUnit.SECONDS))
                            .connectTimeout(5,TimeUnit.SECONDS).readTimeout(9,TimeUnit.SECONDS)
                            .callTimeout(minOf(remaining,if(media)16000L else 10000L),TimeUnit.MILLISECONDS).build()
                        if(activeVpn(cm)||cm.activeNetwork!=network)throw IOException("YouTube network changed")
                        val builder=Request.Builder().url(url.toString())
                        requestHeaders.forEach{(n,v)->builder.header(n,v)}
                        builder.header("Accept-Encoding","identity")
                        val payload=if(requestMethod=="POST")requestBody.toByteArray().toRequestBody(getRequestProperty("Content-Type")?.toMediaTypeOrNull()) else null
                        val req=builder.method(requestMethod,payload).build()
                        client!!.newCall(req).execute().use { response ->
                            val data=capture(response,range,media)
                            code=response.code
                            headers=TreeMap<String,List<String>>(String.CASE_INSENSITIVE_ORDER).apply {
                                response.headers.names().forEach { put(it,response.headers.values(it)) }
                                if(response.isSuccessful)put("Content-Length",listOf(data.size.toString()))
                            }
                            if(response.isSuccessful){
                                selection.success(profile)
                                window?.success(data.size.toLong(),SystemClock.elapsedRealtime()-began,index+1)
                            }
                            input=ByteArrayInputStream(data);connected=true
                            Log.i(TAG,"YouTube ${if(media) "media" else "API"} ByeDPI ${profile.id} HTTP $code attempts=${index+1} bytes=${data.size}")
                        }
                    }
                    return
                }catch(e:IOException){
                    last=e;selection.failure(profile);window?.failure()
                    if(requestMethod=="POST"&&url.path.contains("/like/"))throw e
                    Log.i(TAG,"YouTube ByeDPI profile ${profile.id} unavailable")
                }finally{
                    client?.connectionPool?.evictAll()
                    client?.dispatcher?.executorService?.shutdown()
                }
            }
            throw YouTubeConfigurationUnavailable(last)
        }
        override fun getResponseCode():Int{connect();return code}
        override fun getHeaderFields():Map<String,List<String>>{connect();return headers}
        override fun getHeaderField(name:String?):String?=name?.let{headerFields[it]?.firstOrNull()}
        override fun getInputStream():InputStream{connect();if(code>=400)throw IOException("YouTube HTTP $code");return checkNotNull(input)}
        override fun usingProxy()=true
        override fun disconnect(){input?.close();input=null;connected=false}
    }
}

/** Media3 and offline copying share this upstream; every received range is validated. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class YouTubeMediaSource(private val context: Context, private val userAgent: String, private val picture: Boolean, private val progress: YouTubeConnectionProgress? = null) :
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
            if (!YouTubeTransport.isMedia(next)) throw IOException("Unexpected YouTube media host")
            repeat(4) {
                val c = YouTubeTransport.connection(context, next, progress)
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
                    next = c.getHeaderField("Location")?.let { next.resolve(it) }?.takeIf(YouTubeTransport::isMedia)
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
