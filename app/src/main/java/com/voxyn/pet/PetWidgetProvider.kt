package com.voxyn.pet

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.widget.RemoteViews
import com.voxyn.MainActivity
import com.voxyn.R
import org.koin.core.context.GlobalContext

/**
 * Native Android home-screen widget showing the VOXYN companion at a glance,
 * real listening/assistant status (never claiming listening when stopped), and quick launch.
 * Updates from real state events rather than polling.
 */
class PetWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val state = runCatching { GlobalContext.getOrNull()?.get<PetStateBridge>()?.state?.value }.getOrNull()
            ?: PetPresentationState()
        for (appWidgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(appWidgetId, buildRemoteViews(context, state))
        }
    }

    companion object {
        fun updateAll(context: Context, state: PetPresentationState) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val component = ComponentName(context, PetWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isEmpty()) return
            val views = buildRemoteViews(context, state)
            for (id in ids) {
                manager.updateAppWidget(id, views)
            }
        }

        private fun buildRemoteViews(context: Context, state: PetPresentationState): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_pet)
            val bitmap = renderPetBitmap(state)
            views.setImageViewBitmap(R.id.widget_pet_image, bitmap)
            views.setTextViewText(R.id.widget_pet_name, "${state.character.displayName} · ${state.moodLabel}")
            val statusLine = when {
                state.isListening -> "Listening"
                state.isSpeaking -> "Speaking"
                state.islandState == com.voxyn.overlay.IslandState.STOPPED -> "Listening paused"
                else -> state.bubbleText ?: "VOXYN ready"
            }
            views.setTextViewText(R.id.widget_pet_status, statusLine)

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            views.setOnClickPendingIntent(R.id.widget_pet_root, pendingIntent)
            return views
        }

        private fun renderPetBitmap(state: PetPresentationState): Bitmap {
            val size = 160
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val renderer = PetCanvasRenderer()
            renderer.draw(
                canvas = canvas,
                cx = size / 2f,
                cy = size * 0.54f,
                radius = size * 0.34f,
                state = state,
                motion = PetMotionSnapshot()
            )
            return bitmap
        }
    }
}
