package io.github.threeescooops.readersatlas;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;
import java.text.NumberFormat;

public final class ReadingWidget extends AppWidgetProvider {
    static int[] ids(Context context) {
        return AppWidgetManager.getInstance(context).getAppWidgetIds(new ComponentName(context, ReadingWidget.class));
    }

    static RemoteViews render(Context context, Ledger stats) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.reading_totals);
        NumberFormat number = NumberFormat.getIntegerInstance();
        views.setTextViewText(R.id.reading_totals, context.getString(R.string.reading_totals,
            number.format(stats.books), number.format(stats.countries)));
        Intent open = new Intent(context, AtlasActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        views.setOnClickPendingIntent(R.id.widget, PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE));
        return views;
    }

    static void updateAll(Context context, Ledger stats) {
        int[] widgetIds = ids(context);
        if (widgetIds.length > 0) AppWidgetManager.getInstance(context).updateAppWidget(widgetIds, render(context, stats));
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] widgetIds) {
        manager.updateAppWidget(widgetIds, render(context, Ledger.last(context)));
        StatsJob.schedule(context);
    }

    @Override public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            updateAll(context, Ledger.last(context));
            StatsJob.schedule(context);
        }
    }

    @Override public void onRestored(Context context, int[] oldIds, int[] newIds) {
        onUpdate(context, AppWidgetManager.getInstance(context), newIds);
    }

    @Override public void onDisabled(Context context) {
        StatsJob.cancelAll(context);
    }
}
