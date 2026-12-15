package cc.esdy.ark;

import android.content.Intent;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class NotificationIntentsTest {
    @Test public void notificationActionsCanOnlyNavigateToStatusTabs() {
        assertEquals(QuickNavigation.Item.DOWNLOADS, NotificationIntents.destination("cc.esdy.ark.SHOW_DOWNLOADS"));
        assertEquals(QuickNavigation.Item.LIBRARY, NotificationIntents.destination("cc.esdy.ark.SHOW_LIBRARY"));
        assertNull(NotificationIntents.destination(null));
        assertNull(NotificationIntents.destination(Intent.ACTION_MAIN));
        assertNull(NotificationIntents.destination("cc.esdy.ark.IMPORT"));
    }
}
