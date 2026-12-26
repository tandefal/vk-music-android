package local.vkprototype.ytmusic

import android.net.Network
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

/** Chromium uses CONNECT host:443; the native Linux SOCKS process needs Android-resolved numeric IPs.
 * TLS stays end-to-end in WebView. This loopback adapter never sees the sign-in form or credentials. */
internal class YouTubeLoginTunnel(private val network: Network, private val native: YouTubeTransport.LocalProxy) : Closeable {
    private val listener = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
    val endpoint = listener.localSocketAddress as InetSocketAddress
    private val closed = AtomicBoolean()
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val limit = Semaphore(32)
    private val workers = Executors.newCachedThreadPool { task -> Thread(task, "YouTubeLoginTunnel").apply { isDaemon = true } }

    init {
        workers.execute {
            while (!closed.get()) {
                val peer = try { listener.accept() } catch (_: IOException) { break }
                if (!limit.tryAcquire()) { peer.close(); continue }
                if (!track(peer)) { limit.release(); continue }
                try {
                    workers.execute {
                        try { tunnel(peer) } finally { forget(peer); limit.release() }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) { forget(peer); limit.release() }
            }
        }
    }

    private fun track(socket: Socket): Boolean {
        sockets.add(socket)
        if (!closed.get()) return true
        forget(socket)
        return false
    }

    private fun forget(socket: Socket) { sockets.remove(socket); runCatching { socket.close() } }

    private fun tunnel(peer: Socket) {
        var remote: Socket? = null
        try {
            peer.soTimeout = 10_000
            val input = BufferedInputStream(peer.getInputStream())
            var remaining = 8192
            fun line(): String {
                val buffer = ByteArrayOutputStream()
                while (remaining-- > 0) {
                    val b = input.read()
                    if (b < 0) throw IOException("CONNECT ended")
                    if (b == 10) return buffer.toString("US-ASCII").trimEnd('\r')
                    buffer.write(b)
                }
                throw IOException("CONNECT headers too large")
            }
            val host = connectHost(line()) ?: throw IOException("CONNECT destination not allowed")
            while (line().isNotEmpty()) { /* skip only bounded headers */ }
            for (address in network.getAllByName(host)) {
                if (closed.get()) return
                val candidate = Socket(Proxy(Proxy.Type.SOCKS, native.endpoint))
                if (!track(candidate)) return
                try {
                    candidate.connect(InetSocketAddress(address, 443), 4_000)
                    remote = candidate
                    break
                } catch (_: IOException) { forget(candidate) }
            }
            val target = remote ?: throw IOException("CONNECT upstream unavailable")
            val output = peer.getOutputStream()
            output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
            output.flush()
            peer.soTimeout = 0
            workers.execute {
                try { target.getInputStream().copyTo(output) } catch (_: IOException) {}
                finally { forget(peer); forget(target) }
            }
            input.copyTo(target.getOutputStream())
        } catch (e: IOException) {
            // Neither addresses nor sign-in data belong in the logs.
            android.util.Log.d("YouTubeLoginTunnel", "CONNECT closed: " + e.javaClass.simpleName)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Closing the window shuts the executor down.
        } finally { remote?.let(::forget) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { listener.close() }
        sockets.forEach(::forget)
        workers.shutdownNow()
        native.close()
    }

    companion object {
        internal val domains = listOf("google.com", "youtube.com", "gstatic.com", "googleapis.com", "googleusercontent.com", "ytimg.com", "googlevideo.com", "recaptcha.net")
        internal fun connectHost(line: String): String? {
            val parts = line.split(' ')
            if (parts.size != 3 || parts[0] != "CONNECT" || parts[2] !in setOf("HTTP/1.0", "HTTP/1.1")) return null
            val uri = runCatching { URI("https://" + parts[1]) }.getOrNull() ?: return null
            if (uri.port != 443 || uri.rawUserInfo != null || !uri.rawPath.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null) return null
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            return host.takeIf { name -> domains.any { name == it || name.endsWith(".$it") } }
        }
    }
}
