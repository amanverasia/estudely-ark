package cc.esdy.ark;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.service.notification.StatusBarNotification;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font;
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;

import org.kiwix.libkiwix.JNIKiwix;
import org.kiwix.libzim.Archive;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Offline integration checks on a disposable emulator. See android/README.md for the adb invocation. */
public final class ArkInstrumentation extends Instrumentation {
    private final StringBuilder report = new StringBuilder();
    private Context app;
    private File root;
    private SharedPreferences prefs;

    @Override public void onCreate(Bundle arguments) { start(); }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        try {
            Context target = getTargetContext();
            check(BuildConfig.DEBUG && target.getPackageName().endsWith(".debug"), "debug app required");
            check(LibraryEngine.network(target) == DownloadNetwork.OFFLINE, "disconnect emulator networking first");
            check(target.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty(), "use a fresh emulator");
            check(target.getSystemService(NotificationManager.class).areNotificationsEnabled(), "grant notifications first");
            // The process singleton and services share a sandbox separate from the installed library.
            root = Files.createTempDirectory(target.getCacheDir().toPath(), "ark-test-").toFile();
            prefs = target.getSharedPreferences(root.getName(), Context.MODE_PRIVATE);
            app = new ContextWrapper(target) {
                @Override public Context getApplicationContext() { return this; }
                @Override public File getFilesDir() { return root; }
                @Override public SharedPreferences getSharedPreferences(String name, int mode) { return prefs; }
            };
            LibraryEngine engine = LibraryEngine.get(app);
            testLanguages(engine);
            testResume(engine);
            testJobs(engine);
            testImportGrant();
            testRejectedImport(engine);
            if (android.os.Build.VERSION.SDK_INT >= 29) testDrive();
            testMap();
            testPdf();
            testSearch();
            status = Activity.RESULT_OK;
        } catch (Throwable error) {
            report.append(android.util.Log.getStackTraceString(error));
        } finally {
            if (app != null) {
                SeedJob.schedule(app, false);
                DownloadService.pause(app);
                getTargetContext().deleteSharedPreferences(root.getName());
            }
            if (root != null) remove(root);
            result.putString("stream", "\n" + report);
            finish(status, result);
        }
    }

    private static void remove(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File child : children) remove(child);
        if (!f.delete()) android.util.Log.w("ArkTest", "Could not delete " + f);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private void testLanguages(LibraryEngine engine) {
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.setLocale(Locale.ENGLISH);
        Context english = app.createConfigurationContext(config);
        config.setLocale(Locale.forLanguageTag("hi-IN"));
        Context hindi = app.createConfigurationContext(config);
        ModuleCatalog.Module food = engine.catalog.find("Core/03-Food-and-Growing");
        check(!food.title(english).equals(food.title(hindi)) && !food.description(english).equals(food.description(hindi)),
                "catalogue retained the first language");
        String status = hindi.getString(R.string.download_progress, food.title(hindi));
        check(status.contains(food.title(hindi)) && !status.contains("Download"), "fallback download label");
        String peers = hindi.getResources().getQuantityString(R.plurals.peer_count, 2, 2);
        String note = hindi.getString(R.string.download_note, 35, 0.2, "1 MB/s", peers);
        check(note.contains("35%") && note.contains(peers), "notification lost progress or peer count");
        check("1 result".equals(english.getResources().getQuantityString(R.plurals.results, 1, 1))
                && "2 results".equals(english.getResources().getQuantityString(R.plurals.results, 2, 2)),
                "search result quantity");
        report.append("PASS localized catalogue, progress, notifications and quantities\n");
    }

    private void testResume(LibraryEngine e) {
        check(e.storageRoot().equals(root), "expected isolated engine storage");
        String first = e.catalog.modules.get(0).id, second = e.catalog.modules.get(1).id;
        long metadata = e.torrentIndex().get("MANIFEST.tsv") + e.torrentIndex().get("MANIFEST.tsv.sig");
        e.testWebSeedOnly = true; // no trackers/DHT; never invoke the HTTP fallback
        for (String subject : Arrays.asList(first, first, second)) {
            e.setSelected(Collections.singleton(subject));
            try {
                e.start();
                check(e.status() != null && e.wantedProgress()[1] == e.catalog.find(subject).bytes + metadata,
                        "wrong priorities after starting " + subject);
            } finally {
                e.stop();
            }
            check(!e.isRunning() && new File(root, "engine/resume.dat").length() > 0
                    && subject.equals(prefs.getString("resumeFor", "")), "resume checkpoint missing");
        }
        report.append("PASS native session start, resume and changed selection\n");
    }

    private void testJobs(LibraryEngine e) throws Exception {
        JobScheduler jobs = app.getSystemService(JobScheduler.class);
        SeedJob.schedule(app, true);
        JobInfo seed = jobs.getPendingJob(SeedJob.ID);
        check(seed != null && seed.isRequireCharging() && seed.isPeriodic()
                && seed.getNetworkType() == JobInfo.NETWORK_TYPE_UNMETERED, "unexpected sharing constraints");
        SeedJob.schedule(app, false);
        check(jobs.getPendingJob(SeedJob.ID) == null, "seed still scheduled");
        e.setWaitingForNetwork(true);
        DownloadService.restorePending(app);
        List<JobInfo> pending = jobs.getAllPendingJobs();
        check(pending.size() == 1 && pending.get(0).getNetworkType() == JobInfo.NETWORK_TYPE_UNMETERED,
                "download did not defer to Wi-Fi");
        CountDownLatch paused = new CountDownLatch(1);
        Consumer<String> listener = message -> { if (e.pausedByUser()) paused.countDown(); };
        e.addListener(listener);
        try {
            NotificationManager manager = app.getSystemService(NotificationManager.class);
            Notification n = waitingNotification(manager);
            check((n.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0, "repeated alerts enabled");
            n.actions[0].actionIntent.send();
            check(paused.await(5, TimeUnit.SECONDS) && !e.waitingForNetwork() && jobs.getAllPendingJobs().isEmpty(),
                    "notification did not cancel the pending download");
        } finally {
            e.removeListener(listener);
        }
        report.append("PASS charging constraints and Stop waiting notification\n");
    }

    private static Notification waitingNotification(NotificationManager manager) {
        long end = SystemClock.elapsedRealtime() + 5000;
        do {
            for (StatusBarNotification notification : manager.getActiveNotifications()) {
                Notification n = notification.getNotification();
                if (DownloadService.CHANNEL.equals(n.getChannelId())) return n;
            }
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < end);
        throw new AssertionError("waiting notification not posted");
    }

    private void testRejectedImport(LibraryEngine engine) throws Exception {
        try (PackServer sender = new PackServer(0, Collections.emptyMap(), new byte[]{1}, new byte[]{2}, "ABCDEF")) {
            String url = "http://127.0.0.1:" + sender.port() + "/s/" + sender.token() + "/";
            ImportService.startHttp(app, url, new ArrayList<>(engine.selected()));
            long deadline = SystemClock.elapsedRealtime() + 10_000;
            PackImport.Summary result;
            do {
                SystemClock.sleep(50);
                result = ImportService.isRunning() ? null : ImportService.takeSummary();
            } while (result == null && SystemClock.elapsedRealtime() < deadline);
            check(result != null && result.failed == 1 && result.imported == 0 && engine.verified().isEmpty()
                    && !new File(engine.packDir(), "MANIFEST.tsv").isFile(), "invalid import was not rejected");
            check(engine.importAllowed(), "import did not release library");
        }
        report.append("PASS foreground import rejects an invalid manifest and releases the library\n");
    }

    private void testImportGrant() {
        Uri picked = DocumentsContract.buildTreeDocumentUri("cc.esdy.ark.test", "picked");
        ImportService.saveTree(app, picked);
        check(picked.equals(ImportService.savedTree(app)), "lost picked tree");
        ImportService.releaseOrphan(app, picked);
        check(ImportService.savedTree(app) == null, "stale drive grant after cancellation");
        report.append("PASS import grant lifecycle\n");
    }

    @android.annotation.TargetApi(29)
    private void testDrive() {
        ContentResolver resolver = ContentResolver.wrap(new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri, String[] fields, String where, String[] args, String order) {
                MatrixCursor rows = new MatrixCursor(fields);
                String id = DocumentsContract.getDocumentId(uri);
                if ("picked".equals(id)) rows.addRow(new Object[]{"child-id", "Pack", DocumentsContract.Document.MIME_TYPE_DIR, null});
                if ("child-id".equals(id)) rows.addRow(new Object[]{"manifest-id", "MANIFEST.tsv", "text/plain", 123});
                return rows;
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { throw new AssertionError(); }
            @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new AssertionError(); }
            @Override public int delete(Uri uri, String where, String[] args) { throw new AssertionError(); }
        });
        Context drive = new ContextWrapper(app) {
            @Override public ContentResolver getContentResolver() { return resolver; }
        };
        Uri picked = DocumentsContract.buildTreeDocumentUri("cc.esdy.ark.test", "picked");
        List<Uri> roots = SafPackSource.packRoots(drive, picked);
        check(roots.size() == 1 && "child-id".equals(DocumentsContract.getDocumentId(roots.get(0))), "wrapper not resolved");
        SafPackSource source = new SafPackSource(drive, roots.get(0));
        check(source.exists("MANIFEST.tsv") && !source.exists("missing"), "incorrect SAF file listing");
        report.append("PASS SAF wrapper with opaque document IDs\n");
    }

    private void testMap() throws Exception {
        Files.write(new File(root, "test.pmtiles").toPath(), new byte[]{0, 1, 2, 3, 4});
        WebResourceRequest request = new WebResourceRequest() {
            @Override public Uri getUrl() { return Uri.parse("https://" + PackWebClient.HOST + "/test.pmtiles?ark-range=bytes%3D2-3"); }
            @Override public boolean isForMainFrame() { return false; }
            @Override public boolean isRedirect() { return false; }
            @Override public boolean hasGesture() { return false; }
            @Override public String getMethod() { return "GET"; }
            @Override public Map<String, String> getRequestHeaders() { return Collections.emptyMap(); }
        };
        WebResourceResponse r = new PackWebClient(root).shouldInterceptRequest(null, request);
        check(r.getStatusCode() == 206 && "bytes 2-3/5".equals(r.getResponseHeaders().get("Content-Range"))
                && Arrays.equals(new byte[]{2, 3}, LibraryEngine.readAll(r.getData())), "incorrect WebView tile slice");
        report.append("PASS map WebView range response\n");
    }

    private void testPdf() throws Exception {
        File file = new File(root, "chapters.pdf");
        PDFBoxResourceLoader.init(getTargetContext());
        try (PDDocument document = new PDDocument()) {
            PDPage first = new PDPage(), second = new PDPage();
            document.addPage(first);
            document.addPage(second);
            PDDocumentOutline outline = new PDDocumentOutline();
            document.getDocumentCatalog().setDocumentOutline(outline);
            PDOutlineItem chapter = new PDOutlineItem(), child = new PDOutlineItem();
            chapter.setTitle("One");
            chapter.setDestination(first);
            child.setTitle("Two");
            child.setDestination(second);
            chapter.addLast(child);
            outline.addLast(chapter);
            try (PDPageContentStream content = new PDPageContentStream(document, second)) {
                content.beginText();
                content.setFont(PDType1Font.HELVETICA, 12);
                content.newLineAtOffset(40, 600);
                content.showText("Only on the second page");
                content.endText();
            }
            document.save(file);
        }
        try (PDDocument document = PdfReading.open(getTargetContext(), file)) {
            List<PdfReading.Chapter> outline = PdfReading.outline(document);
            check(outline.size() == 2 && outline.get(0).page == 0 && outline.get(1).page == 1
                    && outline.get(1).depth == 1 && "Two".equals(outline.get(1).title), "wrong chapter target");
            check(PdfReading.text(document, 0).isEmpty()
                    && PdfReading.text(document, 1).equals("Only on the second page"), "wrong page text");
        }
        report.append("PASS nested PDF outline and page-specific text\n");
    }

    private void testSearch() throws Exception {
        File book = new File(app.getCacheDir(), "ark-test.zim");
        if (!book.isFile()) {
            report.append("SKIP native search: supply the Python Docs fixture\n");
            return;
        }
        new JNIKiwix(getTargetContext());
        Archive archive = new Archive(book.getAbsolutePath());
        try {
            AtomicInteger calls = new AtomicInteger();
            List<ZimSearch.Result> cancelled = ZimSearch.find(archive, "list", 25, () -> calls.incrementAndGet() >= 6);
            check(calls.get() >= 6 && cancelled.isEmpty(), "did not cancel inside archive");
            List<ZimSearch.Result> hits = ZimSearch.find(archive, "list", 2, () -> false);
            check(!hits.isEmpty() && hits.size() <= 2 && archive.hasEntryByPath(hits.get(0).path), "invalid search results");
        } finally {
            archive.dispose();
        }
        report.append("PASS native ZIM cancellation and new search\n");
    }
}
