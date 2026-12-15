package cc.esdy.ark;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

final class NotificationIntents {
    // Actions distinguish PendingIntents and survive a process restart. They only open passive tabs.
    private static final String LIBRARY = "cc.esdy.ark.SHOW_LIBRARY", DOWNLOADS = "cc.esdy.ark.SHOW_DOWNLOADS";

    private NotificationIntents() {}

    static PendingIntent openMainActivity(Context context) {
        return open(context, LIBRARY);
    }

    static PendingIntent downloads(Context context) {
        return open(context, DOWNLOADS);
    }

    private static PendingIntent open(Context context, String action) {
        // Reuse the top activity, but never finish a study editor or catalogue underneath a reader.
        Intent open = new Intent(context, MainActivity.class).setAction(action).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE);
    }

    static QuickNavigation.Item destination(String action) {
        if (DOWNLOADS.equals(action)) return QuickNavigation.Item.DOWNLOADS;
        if (LIBRARY.equals(action)) return QuickNavigation.Item.LIBRARY;
        return null;
    }
}
