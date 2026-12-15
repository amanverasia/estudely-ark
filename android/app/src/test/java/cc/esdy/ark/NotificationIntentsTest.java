package cc.esdy.ark;

import android.content.Intent;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class NotificationIntentsTest {
    @Test public void mainActivityFlagsReuseExistingActivity() {
        assertEquals(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP,
                NotificationIntents.MAIN_ACTIVITY_FLAGS);
    }
}
