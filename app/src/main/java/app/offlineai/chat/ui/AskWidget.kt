package app.offlineai.chat.ui

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.offlineai.chat.R

/**
 * The home screen widget: Ask Nyx opens a new chat, the microphone a new chat to talk in, and the
 * picture button Pictures. It holds nothing of the chats, so it needs no updating.
 */
class AskWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = views(context)
        for (id in ids) manager.updateAppWidget(id, views)
    }

    companion object {
        fun views(context: Context): RemoteViews = RemoteViews(context.packageName, R.layout.widget_ask).apply {
            setOnClickPendingIntent(R.id.widget_ask, open(context, 1, MainActivity.ACTION_NEW_CHAT))
            setOnClickPendingIntent(R.id.widget_talk, open(context, 2, MainActivity.ACTION_TALK))
            val main = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pictures = Intent(context, PicturesActivity::class.java)
            setOnClickPendingIntent(R.id.widget_picture, PendingIntent.getActivities(context, 3, arrayOf(main, pictures),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }

        private fun open(context: Context, code: Int, action: String): PendingIntent {
            val i = Intent(context, MainActivity::class.java).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            return PendingIntent.getActivity(context, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}
