package ru.luxbridge;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.util.SizeF;
import android.widget.RemoteViews;

import java.util.LinkedHashMap;
import java.util.Map;

public final class LuxWidget extends AppWidgetProvider {
    private static final String CLICK = "ru.luxbridge.WIDGET_CLICK";
    private static final int WIDE_WIDTH = 100;
    private static final int FULL_WIDTH = 156;
    private static final int FULL_HEIGHT = 104;

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        for (int id : ids) update(context, manager, id, manager.getAppWidgetOptions(id));
    }

    @Override public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) {
        update(context, manager, id, options);
    }

    @Override public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (!CLICK.equals(intent.getAction()) || !Connection.prefs(context).contains("key")) return;
        try {
            context.startForegroundService(new Intent(context, LightService.class).setAction(LightService.TOGGLE));
        } catch (IllegalStateException ignored) {
            refresh(context);
        }
    }

    static void refresh(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        if (manager == null) return;
        ComponentName widget = new ComponentName(context, LuxWidget.class);
        for (int id : manager.getAppWidgetIds(widget)) update(context, manager, id, manager.getAppWidgetOptions(id));
    }

    private static void update(Context context, AppWidgetManager manager, int id, Bundle options) {
        LightService.Status status = LightService.status();
        boolean paired = Connection.prefs(context).contains("key");
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(context, 2, new Intent(context, MainActivity.class), flags);
        PendingIntent action = paired ? PendingIntent.getBroadcast(context, 3,
                new Intent(context, LuxWidget.class).setAction(CLICK), flags) : open;
        String mode = status.auto == null ? "—" : status.auto ? (status.active ? "вкл." : "пауза") : "выкл.";
        String actionLabel = status.connected ? Boolean.TRUE.equals(status.auto) ? "Выключить" : "Включить" : "Подключить";
        String lux = (status.lux == null ? "—" : status.lux) + " лк";
        String symbol = status.connected ? Boolean.TRUE.equals(status.auto) ? "●" : "◐" : "○";
        String connection = status.connected ? "Wi-Fi" : "Нет связи";
        String description = "Автояркость " + mode + ", " + connection + ", " + lux + ". " + actionLabel;

        RemoteViews compact = new RemoteViews(context.getPackageName(), R.layout.widget_compact);
        compact.setTextViewText(R.id.widget_mode, symbol);
        compact.setTextViewText(R.id.widget_info, lux);
        compact.setContentDescription(R.id.widget_root, description);
        compact.setOnClickPendingIntent(R.id.widget_root, action);

        RemoteViews wide = new RemoteViews(context.getPackageName(), R.layout.widget_wide);
        wide.setTextViewText(R.id.widget_mode, status.connected ? "Авто · " + mode : connection);
        wide.setTextViewText(R.id.widget_info, lux);
        wide.setTextViewText(R.id.widget_toggle, symbol);
        wide.setContentDescription(R.id.widget_toggle, description);
        wide.setOnClickPendingIntent(R.id.widget_root, open);
        wide.setOnClickPendingIntent(R.id.widget_toggle, action);

        RemoteViews full = new RemoteViews(context.getPackageName(), R.layout.widget);
        full.setTextViewText(R.id.widget_mode, "Автояркость · " + mode);
        full.setTextViewText(R.id.widget_info, connection + " · " + lux);
        full.setTextViewText(R.id.widget_toggle, actionLabel);
        full.setOnClickPendingIntent(R.id.widget_root, open);
        full.setOnClickPendingIntent(R.id.widget_toggle, action);

        if (Build.VERSION.SDK_INT >= 31) {
            Map<SizeF, RemoteViews> layouts = new LinkedHashMap<>();
            layouts.put(new SizeF(36, 34), compact);
            layouts.put(new SizeF(WIDE_WIDTH, 34), wide);
            layouts.put(new SizeF(FULL_WIDTH, FULL_HEIGHT), full);
            manager.updateAppWidget(id, new RemoteViews(layouts));
        } else {
            int width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, WIDE_WIDTH);
            int height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 34);
            manager.updateAppWidget(id, width >= FULL_WIDTH && height >= FULL_HEIGHT ? full
                    : width >= WIDE_WIDTH ? wide : compact);
        }
    }
}
