package com.markfoundry.gallery.ui.viewer

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.open.withoutThisApp

/** Hand-offs to other apps. Each returns false when no app can take it, so the viewer can say so. */
internal object ViewerIntents {
    // formats: the app is itself an "Open with" target now; the chooser leaves it out.
    fun openWith(context: Context, item: MediaItem): Boolean =
        start(context, view(item).withoutThisApp(context, "Open with"))

    /** The system editor: used only until the shell wires the in-app editor route (see `ViewerScreen.onEdit`). */
    fun edit(context: Context, item: MediaItem): Boolean =
        start(context, Intent(Intent.ACTION_EDIT).setDataAndType(item.uri, item.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))

    /** "Set as": wallpaper, contact photo and whatever else the phone offers. */
    fun setAs(context: Context, item: MediaItem): Boolean {
        val intent = Intent(Intent.ACTION_ATTACH_DATA)
            .setDataAndType(item.uri, item.mime)
            .putExtra("mimeType", item.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return start(context, Intent.createChooser(intent, "Set as"))
    }

    private fun view(item: MediaItem) =
        Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, item.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private fun start(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
