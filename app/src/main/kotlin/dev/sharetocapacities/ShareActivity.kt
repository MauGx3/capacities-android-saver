package dev.sharetocapacities

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import dev.sharetocapacities.core.Intake
import dev.sharetocapacities.core.Urls

/** Stores the link, schedules the save and gets out of the way. */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receive()
        finish()
    }

    private fun receive() {
        val text = intent?.takeIf { it.action == Intent.ACTION_SEND }
            ?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        val url = Urls.extract(text)
        if (url == null) {
            toast("No web link found")
            return
        }
        when (val intake = app.store.intake(url)) {
            is Intake.Queued -> {
                SaveWorker.enqueue(this, intake.record.id)
                toast("Saving")
            }
            is Intake.AlreadySaved -> {
                Notifications.alreadySaved(this, intake.record)
                toast("Already saved")
            }
        }
    }

    private fun toast(message: String) = Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
}
