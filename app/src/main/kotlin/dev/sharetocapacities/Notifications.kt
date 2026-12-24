package dev.sharetocapacities

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import dev.sharetocapacities.core.Reader
import dev.sharetocapacities.core.SaveRecord
import dev.sharetocapacities.core.Urls

/** Notifications carry titles, links and record ids. Never a key. */
object Notifications {
    const val WORKING_ID = 1
    private const val SAVE_ID = 2
    private const val CHANNEL = "saves"

    fun createChannel(context: Context) {
        val channel = NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName("Saves")
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    fun working(context: Context): Notification =
        builder(context, "Saving to Capacities", null).setOngoing(true).build()

    fun saved(context: Context, record: SaveRecord) {
        val linkOnly = record.reader == Reader.NONE
        val notification = builder(context, if (linkOnly) "Saved, link only" else "Saved", record.title ?: record.url)
        openIntent(record)?.let {
            notification.setContentIntent(
                PendingIntent.getActivity(context, record.id.hashCode(), it, PendingIntent.FLAG_IMMUTABLE),
            )
        }
        if (linkOnly && context.app.settings.hasFirecrawlKey && Urls.isPublic(record.url)) {
            notification.add(context, SaveAction.FIRECRAWL, record.id)
        }
        show(context, record.id, notification)
    }

    /** A failed save, or a failed Firecrawl retry of a saved link. */
    fun failed(context: Context, record: SaveRecord) {
        val retry = if (record.linkOnly) SaveAction.FIRECRAWL else SaveAction.RETRY
        val text = "${record.error}\n${record.url}"
        val notification = builder(context, "Not saved", text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        if (record.linkOnly) notification.setContentTitle("Still link only")
        notification.add(context, retry, record.id)
        show(context, record.id, notification)
    }

    fun alreadySaved(context: Context, record: SaveRecord) {
        val notification = builder(context, "Already saved", record.url)
        notification.add(context, SaveAction.SAVE_AGAIN, record.id)
        show(context, record.id, notification)
    }

    fun cancel(context: Context, id: String) = NotificationManagerCompat.from(context).cancel(id, SAVE_ID)

    /** The object in Capacities, or null before it exists. */
    fun openIntent(record: SaveRecord): Intent? {
        val space = record.spaceId ?: return null
        val obj = record.objectId ?: return null
        return Intent(Intent.ACTION_VIEW, "https://app.capacities.io/$space/$obj".toUri())
    }

    private fun builder(context: Context, title: String, text: String?) =
        NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_save)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
                ),
            )

    private fun NotificationCompat.Builder.add(context: Context, action: SaveAction, id: String) {
        val intent = Intent(context, ActionReceiver::class.java)
            .setAction(action.name)
            .setData("save:$id".toUri())
        addAction(0, action.label, PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE))
    }

    @SuppressLint("MissingPermission")
    private fun show(context: Context, id: String, notification: NotificationCompat.Builder) {
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        // Without permission the list in the app still shows the state and the actions.
        if (allowed) NotificationManagerCompat.from(context).notify(id, SAVE_ID, notification.build())
    }
}
