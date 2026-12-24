package dev.sharetocapacities

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** The things a person can ask for on a save, from a notification or from the list. */
enum class SaveAction(val label: String) {
    SAVE_AGAIN("Save again"),
    RETRY("Retry"),
    FIRECRAWL("Retry with Firecrawl"),
    ;

    fun run(context: Context, id: String) {
        val store = context.app.store
        val changed = when (this) {
            SAVE_AGAIN -> store.saveAgain(id)
            RETRY -> store.retry(id)
            FIRECRAWL -> store.retryWithFirecrawl(id)
        }
        Notifications.cancel(context, id)
        if (changed) SaveWorker.enqueue(context, id, replace = true)
    }
}

class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = SaveAction.entries.firstOrNull { it.name == intent.action } ?: return
        val id = intent.data?.schemeSpecificPart ?: return
        action.run(context, id)
    }
}
