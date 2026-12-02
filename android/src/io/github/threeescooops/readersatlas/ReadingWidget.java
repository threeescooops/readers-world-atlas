package io.github.threeescooops.readersatlas;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.text.format.DateUtils;
import android.widget.RemoteViews;
import java.text.NumberFormat;

public final class ReadingWidget extends AppWidgetProvider {
    static int[] ids(Context context) {
        return AppWidgetManager.getInstance(context).getAppWidgetIds(new ComponentName(context, ReadingWidget.class));
    }

    static RemoteViews render(Context context, Ledger stats) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.reading_totals);
        NumberFormat number = NumberFormat.getIntegerInstance();
        views.setTextViewText(R.id.book_count, number.format(stats.books));
        views.setTextViewText(R.id.country_count, number.format(stats.countries));
        views.setTextViewText(R.id.book_label, context.getResources().getQuantityString(R.plurals.books_read, stats.books));
        views.setTextViewText(R.id.country_label, context.getResources().getQuantityString(R.plurals.countries, stats.countries));
        String time = stats.checked == 0 ? context.getString(R.string.cached_snapshot)
            : context.getString(R.string.updated, DateUtils.formatDateTime(context, stats.checked,
                DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH | DateUtils.FORMAT_SHOW_TIME));
        views.setTextViewText(R.id.updated, time);
        Intent open = new Intent(context, AtlasActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        views.setOnClickPendingIntent(R.id.widget, PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE));
        return views;
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] widgetIds) {
        manager.updateAppWidget(widgetIds, render(context, Ledger.last(context)));
        StatsJob.schedule(context);
    }

    @Override public void onDisabled(Context context) {
        context.getSystemService(android.app.job.JobScheduler.class).cancel(StatsJob.ID);
    }
}
