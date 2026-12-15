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
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.service.notification.StatusBarNotification;
import android.view.View;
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

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
    private final Set<String> stores = java.util.concurrent.ConcurrentHashMap.newKeySet();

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
                @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                    if (name.equals("library")) return prefs;
                    String store = root.getName() + "-" + name;
                    stores.add(store);
                    return target.getSharedPreferences(store, mode);
                }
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
            testReadingLists();
            testStudyBackup(engine);
            testSearch();
            testNearby(engine);
            testSpeech(Locale.US, "This is an offline reading test.");
            testSpeech(Locale.forLanguageTag("hi-IN"), "यह ऑफ़लाइन पढ़ने की जाँच है।");
            status = Activity.RESULT_OK;
        } catch (Throwable error) {
            report.append(android.util.Log.getStackTraceString(error));
        } finally {
            if (app != null) {
                SeedJob.schedule(app, false);
                DownloadService.pause(app);
                getTargetContext().deleteSharedPreferences(root.getName());
                for (String store : stores) getTargetContext().deleteSharedPreferences(store);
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

    private static final String COMPUTING = "Core/07-Computing-and-Documentation";
    private static final String PYTHON = COMPUTING + "/devdocs_en_python_2026-10.zim";
    private static final String DOCTOR = "Core/02-Health-and-Sanitation/Hesperian/"
            + "Where-There-Is-No-Doctor-2025/en_wtnd_2025_01.pdf";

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
        String note = hindi.getString(R.string.download_note, 35, "5 MB", "1 MB/s", peers);
        check(note.contains("35%") && note.contains("5 MB") && note.contains(peers), "notification lost progress, size or peer count");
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
        for (String subject : Arrays.asList(first, first, PYTHON, PYTHON, second)) {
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
        e.setPausedByUser(true);
        e.addSelected(Collections.singleton(PYTHON));
        check(e.waiting().equals(Collections.singleton(PYTHON)) && e.pausedModules().contains(second),
                "adding a book resumed an unrelated paused subject");
        e.setSelected(Collections.singleton(second));
        e.setPausedByUser(false);
        e.clearPausedModules();
        report.append("PASS native session start, resume and changed subject/book selection\n");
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
            check(n.contentIntent.equals(NotificationIntents.downloads(app))
                    && !n.contentIntent.equals(NotificationIntents.openMainActivity(app)), "wrong notification route");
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
            PackImport.Summary result = receive(url, new ArrayList<>(engine.selected()));
            check(result != null && result.failed == 1 && result.imported == 0 && engine.verified().isEmpty()
                    && !new File(engine.packDir(), "MANIFEST.tsv").isFile(), "invalid import was not rejected");
            check(engine.importAllowed(), "import did not release library");
        }
        report.append("PASS foreground import rejects an invalid manifest and releases the library\n");
    }

    private PackImport.Summary receive(String url, ArrayList<String> ids) {
        NearbySession connection = new NearbySession();
        connection.base = url;
        check(ImportService.startNearby(app, connection, ids), "handoff rejected");
        long deadline = SystemClock.elapsedRealtime() + 20_000;
        do {
            SystemClock.sleep(50);
            PackImport.Summary result = ImportService.isRunning() ? null : ImportService.takeSummary();
            if (result != null) return result;
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("copy did not finish");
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
        if (book.length() == LibraryEngine.get(app).torrentIndex().get(PYTHON)) {
            testSavedBook(LibraryEngine.get(app), book);
        } else report.append("SKIP signed book lifecycle: supply the v1 Python Docs fixture\n");
    }

    private void testReadingLists() {
        Bookmark article = Bookmark.of(PYTHON, "array", Bookmark.ARTICLE, "Arrays", "Python");
        Bookmark page = Bookmark.of("Core/Example.pdf", "", 8, "Arrays", "");
        Set<String> none = Collections.emptySet();
        runOnMainSync(() -> {
            Bookmarks.highlight(app, article, 5, "array");
            Bookmarks.highlight(app, article, 5, "array");
            Bookmarks.highlight(app, page, 3, "array");
        });
        check(Bookmarks.all(app).size() == 2 && Bookmarks.highlights(app, article).size() == 1,
                "duplicate titles or passages collided");
        String longNote = new String(new char[Bookmarks.MAX_NOTE]).replace('\0', 'क');
        check(Bookmarks.update(app, article, longNote, none, "", none)
                && !Bookmarks.update(app, article, longNote + "x", none, "Oversized", none)
                && Bookmarks.note(app, article).equals(longNote) && Bookmarks.lists(app).isEmpty(),
                "oversized note lost text or partially updated lists");
        check(Bookmarks.update(app, article, "my note\nहिन्दी", none, "School", none)
                && !Bookmarks.update(app, page, "not saved", none, "school", none)
                && Bookmarks.note(app, page).isEmpty(), "duplicate list changed the note");
        check(Bookmarks.update(app, page, "read later", Collections.singleton("School"), "Later", none)
                && Bookmarks.changeList(app, "School", "Study")
                && Bookmarks.lists(app).get("Study").size() == 2, "list rename lost a book");
        ReadingHistory.clear(app);
        check(Bookmarks.changeList(app, "Study", null) && Bookmarks.lists(app).size() == 1
                && Bookmarks.note(app, article).equals("my note\nहिन्दी") && Bookmarks.all(app).size() == 2,
                "deleting a list or clearing history deleted personal data");
        Set<String> hit = Collections.singleton(Bookmarks.highlights(app, article).get(0).encoded());
        check(Bookmarks.update(app, article, "", none, "", hit) && Bookmarks.highlights(app, article).isEmpty()
                && Bookmarks.note(app, article).isEmpty() && Bookmarks.highlights(app, page).size() == 1,
                "clearing one passage affected another bookmark");
        runOnMainSync(() -> { Bookmarks.remove(app, page); Bookmarks.remove(app, article); });
        check(Bookmarks.lists(app).get("Later").isEmpty() && Bookmarks.all(app).isEmpty()
                && Bookmarks.note(app, page).isEmpty() && Bookmarks.highlights(app, page).isEmpty(),
                "bookmark removal left personal data behind");
        report.append("PASS private notes, lists, highlights and deletion\n");
    }

    private void testSavedBook(LibraryEngine e, File fixture) throws Exception {
        e.cancel = false;
        e.setSelected(Collections.singleton(PYTHON));
        ModuleCatalog.Module python = e.catalog.find(PYTHON), computing = e.catalog.find(COMPUTING);
        File saved = new File(e.packDir(), PYTHON);
        Files.createDirectories(saved.getParentFile().toPath());
        for (String path : ModuleCatalog.ALWAYS) {
            try (java.io.InputStream in = getContext().getAssets().open(path)) {
                Files.copy(in, new File(e.packDir(), path).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Files.copy(fixture.toPath(), saved.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        check(e.readableBook(PYTHON) == null, "unchecked book was already readable");
        try {
            e.start();
            long deadline = SystemClock.elapsedRealtime() + 15_000;
            while (!e.allWantedDone() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50);
            check(e.allWantedDone(), "native torrent did not find the signed fixture");
            e.verifyDownloads(() -> false, m -> check(m == python, "verified a different book"));
        } finally {
            e.stop();
        }
        check(saved.equals(e.readableBook(PYTHON)), "signed book check did not pass");
        LibrarySnapshot snapshot = new LibrarySnapshot(app, e);
        check(snapshot.books.equals(Collections.singletonList(python)) && snapshot.ready.isEmpty()
                && snapshot.additionalBytes(computing) == computing.bytes - python.bytes,
                "one book was confused with a complete subject");
        e.addSelected(Collections.singleton(COMPUTING));
        check(e.isBookVerified(PYTHON) && e.waiting().equals(Collections.singleton(COMPUTING))
                && !e.verified().contains(COMPUTING), "upgrade changed verified scope");
        check(new LibrarySnapshot(app, e).bytes(computing) == python.bytes,
                "the queued upgrade lost the saved book's progress");
        e.removeModule(computing);
        check(e.isBookVerified(PYTHON) && saved.isFile() && e.leftoverSubjects().isEmpty(),
                "cancelling the upgrade removed the saved book");
        try (java.io.RandomAccessFile out = new java.io.RandomAccessFile(saved, "rw")) {
            int first = out.read();
            out.seek(0);
            out.write(first ^ 1);
        }
        LibraryRecheck.Job job = e.beginRecheck();
        check(job != null && Arrays.equals(job.run(() -> e.recheckLibrary(job)), new int[]{0, 1})
                && e.readableBook(PYTHON) == null && e.state(python) == LibraryEngine.State.FAILED,
                "a changed book was still readable after recheck");
        e.removeModule(python);
        check(!saved.exists() && e.selected().isEmpty(), "book removal did not clean up");
        report.append("PASS signed individual book, upgrade cancellation, damage detection and removal\n");
    }

    private void testStudyBackup(LibraryEngine engine) throws Exception {
        Set<String> selection = engine.selected();
        Bookmark article = Bookmark.of(PYTHON, "index", -1, "Python", "Python");
        runOnMainSync(() -> Bookmarks.highlight(app, article, 0, "Python"));
        check(Bookmarks.update(app, article, "एक नोट", Collections.emptySet(), "Read", Collections.emptySet()),
                "adding a reading list failed");
        StudyCard card = StudyCard.create(article, "Language?", "Python")
                .review(java.time.LocalDate.now(), true).quiz(java.time.LocalDate.now(), "PYTHON");
        Map<String, String> deck = Collections.singletonMap(card.id, card.value());
        StudyBackup.restore(app, deck, true);
        ReadingHistory.record(app, new File(engine.packDir(), PYTHON).getAbsolutePath(), "Python", "index", "Home");
        byte[] backup = PortableStore.exportData(app);
        check(!new String(backup, StandardCharsets.UTF_8).contains(root.getAbsolutePath()), "private path exported");
        runOnMainSync(() -> Bookmarks.remove(app, article));
        StudyBackup.restore(app, Collections.emptyMap(), true);
        ReadingHistory.clear(app);
        PortableStore.Preview preview = new PortableStore.Preview(app, new ByteArrayInputStream(backup));
        check(preview.missing.size() == 1 && Bookmarks.all(app).isEmpty(), "preview changed reading data");
        preview.restore(true);
        check(StudyBackup.exportData(app).equals(deck) && Bookmarks.note(app, article).equals("एक नोट")
                && Bookmarks.highlights(app, article).size() == 1 && Bookmarks.lists(app).get("Read").size() == 1
                && ReadingHistory.last(app, new File(engine.packDir(), PYTHON).getAbsolutePath()) != null
                && selection.equals(engine.selected()) && engine.pausedByUser(), "restore lost data or changed downloads");
        report.append("PASS portable notes, highlights, history, study schedule and quiz with missing source\n");
    }

    private static byte[] visit(String url, String language) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(10000);
        connection.setRequestProperty("Accept-Language", language);
        try (InputStream input = connection.getInputStream()) {
            return LibraryEngine.readAll(input);
        } finally { connection.disconnect(); }
    }

    private void testNearby(LibraryEngine engine) throws Exception {
        File zim = new File(app.getCacheDir(), "ark-test.zim"), pdf = new File(app.getCacheDir(), "ark-test.pdf");
        if (zim.length() != engine.torrentIndex().get(PYTHON) || pdf.length() != engine.torrentIndex().get(DOCTOR)) {
            report.append("SKIP nearby and citations: supply both signed v1 fixtures\n");
            return;
        }
        PackImport.Manifest signed = PackImport.readAndVerify(name -> app.getAssets().open(name), SshSig.releaseKey());
        PackImport.checkCompatible(signed, engine.torrentIndex());
        Map<String, File> books = new java.util.LinkedHashMap<>();
        books.put(PYTHON, zim);
        books.put(DOCTOR, pdf);
        try (PackServer sender = new PackServer(0, books, signed.bytes, signed.signature.getBytes(StandardCharsets.US_ASCII),
                PackServer.newCode(), null, app)) {
            String url = "http://127.0.0.1:" + sender.port() + "/s/" + sender.token() + "/";
            String shelf = new String(visit(url, "hi-IN"), StandardCharsets.UTF_8);
            java.util.regex.Matcher link = java.util.regex.Pattern.compile("/book/(\\d+)/").matcher(shelf);
            check(shelf.contains("lang=\"hi\"") && link.find() && !shelf.contains("एक नोट"), "missing Hindi room");
            String number = link.group(1);
            String page = new String(visit(url + "book/" + number + "/", "en"), StandardCharsets.UTF_8);
            String results = new String(visit(url + "find/" + number + "?q=asyncio", "en"), StandardCharsets.UTF_8);
            check(page.contains("Python") && results.contains("/book/" + number + "/") && sender.visitorCount() == 1,
                    "missing article, search results or visitor");
            check(Arrays.equals(visit(url + "view/" + DOCTOR, "en"), Files.readAllBytes(pdf.toPath())), "wrong PDF");
            report.append("PASS Hindi browser shelf, real ZIM article and search, PDF and visitor count\n");
            ArrayList<String> ids = new ArrayList<>(books.keySet());
            ids.add(COMPUTING);
            check(receive(url, ids).failed > 0 && engine.verified().isEmpty(), "accepted a changed offer");
            ids.remove(COMPUTING);
            HttpPackSource source = new HttpPackSource(url);
            List<PackImport.SubjectPlan> plans = PackImport.plan(signed, engine.catalog, engine.packDir(), source, engine.verified());
            check(PackImport.defaultSelection(plans).equals(books.keySet()), "offered unselected books");
            PackImport.Summary stopped = PackImport.copy(signed, PackImport.select(plans, Collections.singleton(PYTHON)),
                    source, engine.packDir(), new PackImport.Progress() {
                        boolean stop;
                        @Override public void subject(String id, PackImport.Status status) {}
                        @Override public void file(String id, String path, long bytes, long total) { stop = bytes > 0; }
                        @Override public boolean cancelled() { return false; }
                        @Override public boolean interrupted() { return stop; }
                    }, engine::commitEdition);
            long partial = PackImport.partialBytes(engine.packDir());
            check(stopped.cancelled && partial > 0 && partial < zim.length() && engine.verified().isEmpty(),
                    "interruption lost a prefix or published unverified bytes");
            plans = PackImport.plan(signed, engine.catalog, engine.packDir(), source, engine.verified());
            long remaining = 0;
            for (PackImport.SubjectPlan plan : plans) remaining += plan.missingBytes;
            check(remaining == zim.length() + pdf.length() - partial, "wrong remaining byte count");
            PackImport.Summary done = receive(url, ids);
            check(done.imported == 2 && done.failed == 0 && engine.verified().equals(books.keySet())
                    && PackImport.partialBytes(engine.packDir()) == 0, "signed copy failed");
            check(receive(url, ids).alreadySaved == 2, "duplicate copy");
            report.append("PASS changed offer rejected, interrupted transfer resumed, two verified books, duplicate skipped\n");
        }
        LibraryRecheck.Job job = engine.beginRecheck();
        check(job != null && Arrays.equals(job.run(() -> engine.recheckLibrary(job)), new int[]{2, 0}), "recheck failed");
        ReadinessSnapshot state = new ReadinessSnapshot(app);
        check(state.manifestValid && state.canShare() && state.files.archives == 1 && state.files.pdfs == 1
                && state.lastFullCheck > 0 && state.files.missingFiles == 0, "wrong readiness after recheck");
        report.append("PASS readiness from signed inventory and user-initiated full check\n");
        testQuickFind(engine);
        for (String question : Arrays.asList("What is asyncio?", "local traditions", "asyncio क्या है?")) {
            long before = SystemClock.elapsedRealtime();
            AskLibrary.Result answer = AskLibrary.search(app, question, null, () -> false);
            long ms = SystemClock.elapsedRealtime() - before;
            check(answer.error == 0 && !answer.hits.isEmpty(),
                    "no evidence for " + question + " across " + answer.articles + " articles and " + answer.pages + " pages");
            AskEvidence.Hit hit = answer.hits.get(0);
            android.content.Intent citation = AskLibrary.reader(app, hit);
            check(citation != null && (question.contains("asyncio")
                    ? PYTHON.equals(hit.book) && hit.entry.equals(citation.getStringExtra("entry")) && hit.entry.equals("library/asyncio")
                    : DOCTOR.equals(hit.book) && citation.getIntExtra(PdfActivity.BOOKMARK_PAGE, -1) == 1),
                    "wrong citation: " + hit.book + " page=" + hit.page + " entry=" + hit.entry);
            report.append("PASS Ask Ark ").append(question).append(" → ").append(hit.page < 0 ? hit.entry : "p. " + (hit.page + 1))
                    .append(" in ").append(ms).append(" ms; process PSS ").append(android.os.Debug.getPss()).append(" KiB\n");
        }
    }

    private void testQuickFind(LibraryEngine engine) throws Exception {
        // Run both queues on this instrumentation thread so delivery finishes before each check.
        LibrarySearchWork work = new LibrarySearchWork(Runnable::run, Runnable::run);
        LibrarySearch search = new LibrarySearch();
        class Hits implements LibrarySearch.Results {
            final List<String> books = new ArrayList<>();
            final List<String> entries = new ArrayList<>();
            int total = -1;
            boolean unavailable;
            @Override public void titles(List<ModuleCatalog.Module> rows) {
                for (ModuleCatalog.Module book : rows) books.add(book.id);
            }
            @Override public void progress(int position, int count) {}
            @Override public void group(String book, String title, List<ZimSearch.Result> rows) {
                if (book.equals(PYTHON)) {
                    for (ZimSearch.Result row : rows) entries.add(row.path);
                }
            }
            @Override public void finished(int articles, int archives, boolean missing) {
                total = articles;
                unavailable = missing;
            }
        }
        Hits python = new Hits();
        work.start(request -> search.search(app, request, "python", python));
        check(python.books.equals(Collections.singletonList(PYTHON)) && python.total > 0
                && python.total == python.entries.size(), "missing saved archive title or Python articles");
        Hits doctor = new Hits();
        work.start(request -> search.search(app, request, "doctor", doctor));
        check(doctor.total == 0 && !doctor.unavailable && doctor.books.equals(Collections.singletonList(DOCTOR)),
                "Quick Find included unsaved chapters or skipped the saved PDF");
        Hits alias = new Hits();
        work.start(request -> search.search(app, request, "Python Docs", alias));
        check(alias.total >= 0 && alias.books.equals(Collections.singletonList(PYTHON)), "missing or repeated embedded title");
        Hits punctuation = new Hits();
        work.start(request -> search.search(app, request, "???", punctuation));
        check(punctuation.total == 0 && !punctuation.unavailable && punctuation.books.isEmpty(),
                "punctuation listed all saved books");
        report.append("PASS Quick Find: archive title and articles together, PDF limited to the saved chapter\n");

        File archive = engine.readableBook(PYTHON);
        File away = new File(root, "removed.zim");
        String entry = python.entries.get(0);
        Files.move(archive.toPath(), away.toPath());
        LibrarySnapshot partial;
        try {
            Hits missing = new Hits();
            work.start(request -> search.search(app, request, "python", missing));
            partial = new LibrarySnapshot(app, engine);
            check(missing.unavailable && missing.books.isEmpty() && partial.files.books.size() == 1
                    && partial.files.missingFiles == 1 && engine.isBookVerified(PYTHON), "false search miss");
            check(LibrarySearch.reader(app, PYTHON, entry) == null, "opened an obsolete archive");
            AskLibrary.Result limited = AskLibrary.search(app, "asyncio", PYTHON, () -> false);
            check(limited.error == R.string.ask_unavailable && !limited.books.containsKey(PYTHON),
                    "missing archive in scope picker");
        } finally {
            Files.move(away.toPath(), archive.toPath());
        }
        Intent reader = LibrarySearch.reader(app, PYTHON, entry);
        check(reader != null && archive.getAbsolutePath().equals(reader.getStringExtra("path"))
                && entry.equals(reader.getStringExtra("entry")), "lost entry on reopening the archive");
        report.append("PASS Quick Find: metadata, punctuation, missing file, Ask scope and article resolution\n");
        testMovedResult(engine, archive, entry);
        testSearchScreen(engine, partial, new LibrarySnapshot(app, engine));
    }

    private void testMovedResult(LibraryEngine engine, File original, String entry) throws Exception {
        // Use two disposable app directories, without requiring a removable card.
        File cache = app.getExternalCacheDir();
        long required = LibraryMover.MARGIN_BYTES + LibraryMover.treeSize(engine.packDir());
        if (cache == null || Math.min(root.getUsableSpace(), cache.getUsableSpace()) < required) {
            report.append("SKIP search after move: no external cache or insufficient free space\n");
            return;
        }
        File target = Files.createTempDirectory(cache.toPath(), "ark-move-").toFile();
        LibraryMover.Progress progress = new LibraryMover.Progress() {
            @Override public void update(long done, long total) {}
            @Override public boolean cancelled() { return false; }
        };
        try {
            engine.moveLibrary(target, progress);
            Intent moved = LibrarySearch.reader(app, PYTHON, entry);
            File current = engine.readableBook(PYTHON);
            check(!original.exists() && current != null && moved != null
                    && current.getAbsolutePath().equals(moved.getStringExtra("path"))
                    && entry.equals(moved.getStringExtra("entry")), "article still points to previous storage");
            engine.moveLibrary(root, progress);
            check(original.equals(engine.readableBook(PYTHON)), "return move lost the archive");
            report.append("PASS pre-move article result resolved on emulated external storage and library moved back\n");
        } finally {
            remove(target);
        }
    }

    private void testSearchScreen(LibraryEngine engine, LibrarySnapshot partial, LibrarySnapshot full) {
        QuickFind.Session session = new QuickFind.Session();
        session.draft = "python";
        session.submitted = true;
        session.scrollY = 300;
        session.undo = Collections.singletonList("cleared term");
        Bundle state = new Bundle();
        session.save(state);
        QuickFind.Session restored = QuickFind.Session.restore(state);
        check(restored.submitted && restored.draft.equals("python") && restored.scrollY == 300
                && restored.undo == null, "ordinary search state lost or cleared history persisted");
        session.asking = true;
        session.draft = "local traditions";
        session.focus = DOCTOR;
        state.clear();
        session.save(state);
        check(state.isEmpty(), "private question saved to an activity bundle");

        Set<String> original = engine.selected();
        boolean originallyPaused = engine.pausedByUser();
        String food = "Core/03-Food-and-Growing", education = "Core/06-Education-and-Books";
        engine.addSelected(new java.util.HashSet<>(Arrays.asList(food, education)));
        engine.setPausedByUser(true);
        Set<String> selected = engine.selected(), verified = engine.verified(), paused = engine.pausedModules();
        LibraryRecheck.Job checkJob = engine.beginRecheck();
        check(checkJob != null, "could not reserve recheck");
        MainActivity host = (MainActivity) startActivitySync(new Intent(app, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).setAction("cc.esdy.ark.SHOW_DOWNLOADS"));
        LibraryWork jobs = new LibraryWork();
        try {
            clickDownloadControl(host, host.getString(R.string.resume_subject, engine.catalog.find(food).title(host)));
            check(selected.equals(engine.selected()) && verified.equals(engine.verified())
                    && paused.equals(engine.pausedModules()) && engine.pausedByUser() && !engine.waitingForNetwork(),
                    "blocked Resume rewrote queue");
            engine.setModulePaused(food, true);
            engine.setModulePaused(education, true);
            Set<String> allPaused = engine.pausedModules();
            runOnMainSync(host::requestSnapshot);
            clickDownloadControl(host, host.getString(R.string.resume_all));
            check(allPaused.size() == 2 && allPaused.equals(engine.pausedModules()) && engine.pausedByUser()
                    && !engine.waitingForNetwork(), "blocked Resume all cleared individual pauses");
            // Use temporary preferences; never put fixture searches into the installed app's history.
            runOnMainSync(() -> {
                QuickFind find = new QuickFind(host, new cc.esdy.ark.ui.ArkUi(host), prefs,
                        new android.widget.ScrollView(host), session, jobs);
                try {
                    find.update(partial);
                    find.update(full);
                    check(find.showingResults() && session.submitted && DOCTOR.equals(session.focus),
                            "verification dismissed scoped search");
                    find.pause();
                    find.update(full);
                    check(session.submitted && DOCTOR.equals(session.focus), "lifecycle stop cancelled submission");
                    check(find.home() && session.focus == null && !session.submitted, "hidden single-book filter");
                } finally { find.close(); }
            });
            report.append("PASS download notification tab, blocked Resume and Resume all, scoped search, new book and private restoration\n");
        } finally {
            runOnMainSync(host::finish);
            jobs.shutdownNow();
            checkJob.cancel();
            engine.setSelected(original);
            engine.setPausedByUser(originallyPaused);
        }
    }

    private void clickDownloadControl(MainActivity host, String label) {
        long until = SystemClock.elapsedRealtime() + 5000;
        boolean[] clicked = {false};
        do {
            runOnMainSync(() -> {
                ArrayList<View> views = new ArrayList<>();
                host.getWindow().getDecorView().findViewsWithText(views, label,
                        View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION | View.FIND_VIEWS_WITH_TEXT);
                for (View view : views) {
                    if (view.isClickable() && view.isShown() && view.performClick()) {
                        clicked[0] = true;
                        return;
                    }
                }
            });
            if (clicked[0]) return;
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Downloads control not found: " + label);
    }

    private void testSpeech(Locale language, String text) throws Exception {
        CountDownLatch finish = new CountDownLatch(1);
        AtomicInteger reason = new AtomicInteger(-1);
        OfflineSpeech[] voice = new OfflineSpeech[1];
        runOnMainSync(() -> voice[0] = new OfflineSpeech(getTargetContext(), language, new OfflineSpeech.Listener() {
            @Override public void ready() { voice[0].speak("offline", text, 1f); }
            @Override public void range(String id, int start, int end) {}
            @Override public void interrupted(String id) { finish.countDown(); }
            @Override public void done(String id) { reason.set(0); finish.countDown(); }
            @Override public void failed(String id, int message) { reason.set(message); finish.countDown(); }
        }));
        try {
            check(finish.await(20, TimeUnit.SECONDS), "voice initialization timed out");
            check(reason.get() == 0 || reason.get() == R.string.voice_missing || reason.get() == R.string.voice_engine_missing,
                    "unexpected voice error for " + language + ": " + reason.get());
            report.append("PASS ").append(language).append(reason.get() == 0
                    ? " offline utterance completed\n" : " offline voice unavailable, reader declined playback\n");
        } finally { runOnMainSync(voice[0]::close); }
    }
}
