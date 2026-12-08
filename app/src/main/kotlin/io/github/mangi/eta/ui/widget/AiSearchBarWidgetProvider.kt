package io.github.mangi.eta.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.EtaVoiceAssistActivity
import io.github.mangi.eta.ui.MainActivity

/**
 * 桌面胶囊 AI 搜索栏微件：左侧点击打开本应用对话，中间声波点击唤起语音助手，右侧点击直接打开 ChatGPT。
 */
class AiSearchBarWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        for (appWidgetId in appWidgetIds) {
            updateWidget(context, appWidgetManager, appWidgetId)
        }
    }

    private companion object {
        const val CHATGPT_PACKAGE = "com.openai.chatgpt"

        fun updateWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
        ) {
            val views = RemoteViews(context.packageName, R.layout.widget_ai_search_bar)

            val mainIntent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            views.setOnClickPendingIntent(
                R.id.widget_ai_search_area,
                PendingIntent.getActivity(
                    context,
                    1001,
                    mainIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )

            val voiceIntent = Intent(context, EtaVoiceAssistActivity::class.java)
                .setAction(Intent.ACTION_ASSIST)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            views.setOnClickPendingIntent(
                R.id.widget_voice_button,
                PendingIntent.getActivity(
                    context,
                    1002,
                    voiceIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )

            val chatGptIntent = (
                context.packageManager.getLaunchIntentForPackage(CHATGPT_PACKAGE)
                    ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com"))
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            views.setOnClickPendingIntent(
                R.id.widget_chatgpt_button,
                PendingIntent.getActivity(
                    context,
                    1003,
                    chatGptIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
