package local.vkprototype.playback

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import androidx.car.app.notification.CarAppNotificationBroadcastReceiver
import androidx.car.app.validation.HostValidator
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import local.vkprototype.data.autoDownloadKey
import local.vkprototype.data.settingsStore

/**
 * The settings Android Auto opens from the gear over MusicHub's tabs. The car draws them from a list template,
 * and its switch turns in place, which a row of the media catalog cannot do.
 */
class CarSettingsService : CarAppService() {
    // The library's list of Google's car hosts, which its documentation tells apps to use.
    @SuppressLint("PrivateResource")
    override fun createHostValidator(): HostValidator =
        HostValidator.Builder(applicationContext).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()

    override fun onCreateSession(sessionInfo: SessionInfo): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = CarSettingsScreen(carContext)
    }
}

private class CarSettingsScreen(carContext: CarContext) : Screen(carContext) {
    private val store = carContext.applicationContext.settingsStore
    private var autoDownload: Boolean? = null

    init {
        // Followed and not read once, so the switch also turns when the phone turns it.
        lifecycleScope.launch {
            store.data.map { it[autoDownloadKey] == true }.distinctUntilChanged().collect {
                autoDownload = it
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val list = ListTemplate.Builder().setHeader(Header.Builder().setTitle("Настройки").setStartHeaderAction(Action.BACK).build())
        val on = autoDownload ?: return list.setLoading(true).build()
        val autoSave = Row.Builder()
            .setTitle("Скачивать при прослушивании")
            .addText("Треки из «Моей музыки», «Мне нравится» и плейлистов")
            .setToggle(Toggle.Builder { checked -> lifecycleScope.launch { store.edit { it[autoDownloadKey] = checked } } }.setChecked(on).build())
            .build()
        return list.setSingleList(ItemList.Builder().addItem(autoSave).build()).build()
    }
}

/**
 * Android Auto's tap on the gear. The car library's own receiver opens the screen, but it throws on the main thread
 * when the car refuses, which a head unit has done to another music app, and that would stop the music.
 */
@SuppressLint("RestrictedApi")
class CarSettingsReceiver : CarAppNotificationBroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            super.onReceive(context, intent)
        } catch (error: RuntimeException) {
            Log.w("CarSettings", "Android Auto did not open the settings", error)
        }
    }
}

/** The gear's intent, made as CarPendingIntent.getCarApp makes it for a phone, but for [CarSettingsReceiver]. */
internal fun carSettingsIntent(context: Context): PendingIntent {
    val screen = ComponentName(context, CarSettingsService::class.java)
    // shortcut: the car library's private key for the screen to open, as in car-app 1.8.0; check it when the library changes.
    val tap = Intent(Intent.ACTION_VIEW).putExtra("androidx.car.app.notification.COMPONENT_EXTRA_KEY", screen)
        .setClass(context, CarSettingsReceiver::class.java)
    // Mutable: the car puts its own binder into the intent when it sends it.
    val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
    return PendingIntent.getBroadcast(context, 0, tap, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
}
