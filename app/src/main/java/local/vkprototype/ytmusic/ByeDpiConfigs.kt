package local.vkprototype.ytmusic

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/** Data-only strategies from the official strategy list of ByeByeDPI.
 * The upstream data never controls host, listener, executable, files or shell. */
internal object ByeDpiConfigs {
    const val SOURCE = "https://raw.githubusercontent.com/romanvht/ByeByeDPI/master/app/src/main/assets/proxytest_strategies.list"
    private const val LIMIT = 128 * 1024
    data class Strategy(val id: String, val args: List<String>)

    private val aliases = mapOf(
        "--split" to "-s", "--disorder" to "-d", "--oob" to "-o", "--disoob" to "-q", "--fake" to "-f",
        "--fake-offset" to "-O", "--tlsrec" to "-r", "--fake-sni" to "-n", "--ttl" to "-t",
        "--udp-fake" to "-a", "--tlsminor" to "-m", "--auto" to "-A", "--fake-tls-mod" to "-Q",
        "--mod-http" to "-M", "--proto" to "-K", "--oob-data" to "-e", "--md5sig" to "-S", "--drop-sack" to "-Y"
    )
    private val position = Regex("-?\\d{1,4}(?::\\d{1,2}:\\d{1,3})?(?:\\+[shnemr]{1,5})?")
    private val posFlags = setOf("-s", "-d", "-o", "-q", "-f", "-O", "-r")
    private val switches = setOf("-S", "-Y", "-F")
    private fun valid(flag: String, value: String): Boolean {
        return when (flag) {
            in posFlags -> position.matches(value) && value.substringBefore('+').substringBefore(':').toIntOrNull()?.let { it in -4096..4096 } == true &&
                (value.substringBefore('+').split(':').getOrNull(1)?.toIntOrNull()?.let { it in 1..32 } ?: true)
            "-n" -> value == "{sni}"
            "-t" -> value.toIntOrNull()?.let { it in 1..64 } == true
            "-a" -> value.toIntOrNull()?.let { it in 0..10 } == true
            "-m" -> value.toIntOrNull()?.let { it in 0..4 } == true
            "-A" -> value.matches(Regex("[trsn,]{1,20}")) || value.split(',').all { it in setOf("torst","redirect","ssl_err","none") }
            "-Q" -> value.matches(Regex("[ro,]{1,8}")) || value in setOf("rand","orig") || value.matches(Regex("msize=\\d{1,4}"))
            "-M" -> value.matches(Regex("[hdr,]{1,8}"))
            "-K" -> value.matches(Regex("[thui,]{1,8}"))
            "-e" -> value.matches(Regex("[A-Za-z0-9]"))
            else -> false
        }
    }

    internal fun parseLine(line: String): Strategy? {
        val text = line.trim()
        if (text.isEmpty() || text.startsWith("#") || text.length > 1024) return null
        val tokens = text.split(Regex("\\s+"))
        if (tokens.size > 96) return null
        val args = mutableListOf<String>()
        var i = 0
        while (i < tokens.size) {
            val token = tokens[i++]
            if (!token.startsWith("-") || token.length < 2) return null
            val flag: String
            var value: String
            if (token.startsWith("--")) {
                flag = aliases[token.substringBefore('=')] ?: return null
                value = token.substringAfter('=', "")
            } else {
                flag = token.take(2)
                value = token.drop(2)
            }
            if (flag in switches) {
                if (value.isNotEmpty()) return null
                args += flag
            } else {
                if (value.isEmpty()) value = tokens.getOrNull(i++) ?: return null
                if (!valid(flag, value)) return null
                args += flag
                args += value
            }
        }
        if (args.isEmpty() || args.size > 100) return null
        val id = MessageDigest.getInstance("SHA-256").digest(args.joinToString("\u0000").toByteArray())
            .take(8).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
        return Strategy(id, args)
    }

    internal fun parse(text: String): List<Strategy> = text.lineSequence().mapNotNull(::parseLine).distinctBy { it.id }.take(128).toList()

    private val defaults = parse("""
        -s1
        -d1
        -r1+s -s1+s
        --disorder 1 --auto=torst --tlsrec 1+s
        -s1+s -d3+s
        -f-1 -t8 -s1+s
    """.trimIndent())
    private fun prefs(context: Context) = context.getSharedPreferences("youtube-strategies", Context.MODE_PRIVATE)

    internal fun downloadedCount(text: String?): Int = text?.let(::parse)?.size?.takeIf { it >= 3 } ?: 0
    fun downloadedCount(context: Context): Int = downloadedCount(prefs(context).getString("list", null))

    fun observeDownloads(context: Context, onChange: (Int) -> Unit): () -> Unit {
        val store = prefs(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "list" || key == null) onChange(downloadedCount(context))
        }
        store.registerOnSharedPreferenceChangeListener(listener)
        onChange(downloadedCount(context))
        return { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    @Volatile private var cached: List<Strategy>? = null
    fun strategies(context: Context): List<Strategy> {
        cached?.let { return it }
        return (prefs(context).getString("list", null)?.let(::parse).orEmpty().ifEmpty { defaults }).also { cached = it }
    }

    suspend fun refresh(context: Context): Int = withContext(Dispatchers.IO) {
        val connection = URL(SOURCE).openConnection() as HttpURLConnection
        val text = try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 12_000
            connection.readTimeout = 12_000
            if (connection.responseCode != 200) throw IOException("Не удалось загрузить список")
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size()+count > LIMIT) throw IOException("Список слишком большой")
                    output.write(buffer,0,count)
                }
            }
            output.toString("UTF-8")
        } finally { connection.disconnect() }
        val parsed = parse(text)
        if (parsed.size < 3) throw IOException("Нет совместимых настроек")
        val normalized = parsed.joinToString("\n") { it.args.joinToString(" ") }
        if (!prefs(context).edit().putString("list",normalized).putLong("updated",System.currentTimeMillis()).commit())
            throw IOException("Не удалось сохранить настройки")
        cached = parsed
        parsed.size
    }
}
