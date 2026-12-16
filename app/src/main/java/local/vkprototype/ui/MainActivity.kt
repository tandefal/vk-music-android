package local.vkprototype.ui

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import local.vkprototype.playback.PlaybackProbeService

class MainActivity : ComponentActivity() {
    private val probeIntent by lazy { Intent(this, PlaybackProbeService::class.java) }
    private var service by mutableStateOf<PlaybackProbeService?>(null)
    private var bound = false
    /** A voice request such as «включи … в MusicHub», kept until the service is connected. */
    private var voiceQuery: String? = null
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = (binder as PlaybackProbeService.LocalBinder).service
            playVoiceQuery()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A recreated screen must not repeat the request it was opened with.
        if (savedInstanceState == null) voiceQuery = voiceQuery(intent)
        bound = bindService(probeIntent, connection, Context.BIND_AUTO_CREATE)
        setContent { MusicScreen(service, lifecycle) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        voiceQuery = voiceQuery(intent)
        playVoiceQuery()
    }

    private fun playVoiceQuery() {
        val query = voiceQuery ?: return
        val owner = service ?: return
        voiceQuery = null
        owner.playFromSearch(query)
    }

    /** The text of a voice request; an empty one asks for any music. */
    private fun voiceQuery(intent: Intent?): String? = intent?.takeIf { it.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH }
        ?.let { it.getStringExtra(SearchManager.QUERY).orEmpty() }

    override fun onDestroy() {
        if (isFinishing) service?.stopProbe()
        if (bound) unbindService(connection)
        super.onDestroy()
    }
}
