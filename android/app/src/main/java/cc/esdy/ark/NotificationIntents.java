package cc.esdy.ark;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

final class NotificationIntents {
    static final int MAIN_ACTIVITY_FLAGS = Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP;

    private NotificationIntents() {}

    static PendingIntent openMainActivity(Context context) {
        Intent open = new Intent(context, MainActivity.class).setFlags(MAIN_ACTIVITY_FLAGS);
        return PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE);
    }
}
