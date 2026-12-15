package cc.esdy.ark;

import cc.esdy.ark.ui.ArkUi;

import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Version, signing certificate, links, and the licences and credits for the app and the library's content. */
public class AboutActivity extends ArkActivity {
    static final String SITE = "https://ark.esdy.cc", SOURCE = "https://github.com/amanverasia/estudely-ark";
    private ArkUi ui;
    private LinearLayout body;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ui = new ArkUi(this);
        ui.applyWindow(this);
        boolean licences = getIntent().getBooleanExtra("licences", false);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        ArkUi.edgeToEdge(root);
        LinearLayout toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(3), ui.dp(22), ui.dp(3));
        toolbar.addView(ui.iconButton("back", getString(R.string.back), v -> finish()));
        String title = licences ? getString(R.string.licences) : getString(R.string.about);
        setTitle(title);
        TextView heading = ui.heading(title, 16);
        heading.setPaddingRelative(ui.dp(4), 0, 0, 0);
        toolbar.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(toolbar);
        root.addView(ui.divider());
        ScrollView scroll = new ScrollView(this);
        body = ui.column();
        body.setPadding(ui.dp(22), ui.dp(16), ui.dp(22), ui.dp(28));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        if (licences) buildLicences(); else buildAbout();
    }

    private void buildAbout() {
        add(ui.text(getString(R.string.about_intro), 14, ui.ink, false), 0);
        add(ui.text(getString(R.string.installed_version, BuildConfig.VERSION_NAME, installedVersionCode()), 13, ui.muted, false), 14);

        add(ui.heading(getString(R.string.signed_by), 14), 24);
        TextView cert = ui.text(certificateSha256(), 12, ui.muted, false);
        cert.setTypeface(Typeface.MONOSPACE);
        cert.setTextIsSelectable(true);
        add(cert, 6);
        add(ui.text(getString(R.string.certificate, SITE.replace("https://", "")), 12, ui.muted, false), 6);

        add(ui.button(getString(R.string.licences), false, v -> startActivity(new Intent(this, AboutActivity.class).putExtra("licences", true))), 24);
        add(ui.button(getString(R.string.privacy), false, v -> open(SITE + "/privacy")), 10);
        add(ui.button(getString(R.string.source_code), false, v -> open(SOURCE)), 10);
        add(ui.button(getString(R.string.report), false, v -> open(SOURCE + "/issues")), 10);
        add(ui.text(getString(R.string.about_licence), 12, ui.muted, false), 22);
    }

    private void buildLicences() {
        add(ui.heading(getString(R.string.software), 15), 0);
        add(monospace(readAsset("notices.txt")), 8);
        add(monospace(readAsset("pdf-notices.txt")), 8);
        add(ui.heading(getString(R.string.library_content), 15), 24);
        add(monospace(readAsset("credits.txt")), 8);
    }

    private TextView monospace(String text) {
        TextView t = ui.text(text, 11, ui.ink, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        return t;
    }

    private void add(android.view.View v, float topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = ui.dp(topDp);
        body.addView(v, p);
    }

    private void open(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Exception e) { Toast.makeText(this, url, Toast.LENGTH_LONG).show(); } // no browser: at least show the address
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) { return new String(LibraryEngine.readAll(in), StandardCharsets.UTF_8); }
        catch (Exception e) { return getString(R.string.unreadable, name); }
    }

    /** Version code of this installed APK (reflects ABI-specific splits such as 2132/2133). */
    @SuppressWarnings("deprecation")
    private long installedVersionCode() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        } catch (Exception e) {
            return BuildConfig.VERSION_CODE;
        }
    }

    /** SHA-256 of this installed app's signing certificate, read from Android (not hard-coded). */
    @SuppressWarnings("deprecation")
    private String certificateSha256() {
        try {
            Signature[] sigs;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                sigs = info.signingInfo.getApkContentsSigners();
            } else {
                sigs = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_SIGNATURES).signatures;
            }
            byte[] d = MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < d.length; i++) { if (i > 0) sb.append(i % 8 == 0 ? "\n" : ":"); sb.append(String.format("%02x", d[i])); }
            return sb.toString();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
