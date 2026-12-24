package dev.sharetocapacities

import android.app.Application
import android.content.Context
import dev.sharetocapacities.core.Downloader
import dev.sharetocapacities.core.SaveProcessor
import dev.sharetocapacities.core.SaveStore
import dev.sharetocapacities.core.Status
import java.io.File

class App : Application() {
    val store by lazy { SaveStore(File(filesDir, "saves.json")) }
    val settings by lazy { Settings(this) }
    val processor by lazy {
        SaveProcessor(
            store = store,
            downloader = Downloader(),
            phoneReader = WebViewReader(this),
            config = settings::config,
            rememberSpaceId = { settings.spaceId = it },
        )
    }

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannel(this)
        // In case the process died between storing a link and scheduling it.
        store.records.value
            .filter { it.status == Status.PENDING }
            .forEach { SaveWorker.enqueue(this, it.id) }
    }
}

val Context.app: App get() = applicationContext as App
