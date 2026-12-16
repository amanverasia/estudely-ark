package cc.esdy.ark;

import android.app.Application;

/** Reconcile an interrupted restore before any activity, receiver or service can edit personal data. */
public final class ArkApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        PortableStore.journal(this).recover();
    }
}
