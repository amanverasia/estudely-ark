package cc.esdy.ark;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.libtorrent4j.AddTorrentParams;
import org.libtorrent4j.AlertListener;
import org.libtorrent4j.Entry;
import org.libtorrent4j.FileStorage;
import org.libtorrent4j.Priority;
import org.libtorrent4j.SessionManager;
import org.libtorrent4j.SessionParams;
import org.libtorrent4j.SettingsPack;
import org.libtorrent4j.TcpEndpoint;
import org.libtorrent4j.TorrentFlags;
import org.libtorrent4j.TorrentHandle;
import org.libtorrent4j.TorrentInfo;
import org.libtorrent4j.TorrentStatus;
import org.libtorrent4j.alerts.Alert;
import org.libtorrent4j.alerts.SaveResumeDataAlert;
import org.libtorrent4j.swig.announce_entry;
import org.libtorrent4j.swig.settings_pack;
import org.libtorrent4j.swig.torrent_flags_t;

/**
 * The app's one torrent session. Holds the user's module choices (persisted), downloads and seeds the chosen
 * folders of the v1.0 torrent, falls back to the web seed over Android's HTTPS when no peer delivers, and
 * verifies finished modules against the signed manifest with the built-in release key.
 */
public final class LibraryEngine {
    public static final String TORRENT_ASSET = "Estudely-Ark-v1.0-2026-11.torrent";
    private static LibraryEngine instance;

    public static synchronized LibraryEngine get(Context c) {
        if (instance == null) instance = new LibraryEngine(c.getApplicationContext());
        return instance;
    }

    public enum State { NOT_SELECTED, QUEUED, DOWNLOADING, PAUSED, CHECKING, READY, FAILED }

    public final ModuleCatalog catalog;
    public final TorrentInfo ti;
    private final Context appContext;
    private volatile File saveDir;
    private final File stateDir, resumeFile, seedResumeFile;
    private final SharedPreferences prefs;
    private final LibraryRecheck recheck = new LibraryRecheck();
    private long inventoryGeneration;
    private final LibraryMover.Journal moveJournal;
    private boolean recoveryScheduled;
    private volatile boolean moving, recovering, moveRecoveryPending, cleanupDeferred;
    private volatile String recoveryMessage = "";
    private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();
    private final List<String> trackers = new ArrayList<>(), webSeeds = new ArrayList<>();
    private SessionManager session;
    private TorrentHandle handle;
    private volatile String latestMessage = "", checkingModule;
    /** Debug test switches (ignored in release builds). */
    public boolean testWebSeedOnly;
    /** Set to stop a running web-seed fetch quickly (Android's background time limit). */
    public volatile boolean cancel;
    private volatile HttpURLConnection webConnection;
    private volatile java.util.concurrent.CountDownLatch resumeWritten;
    private java.util.concurrent.CountDownLatch stopFinished;
    private boolean stopping;
    private boolean uploadOnly;
    private volatile String resumeSelection = "";
    /** Subjects whose files the running session wants (its file priorities). */
    private Set<String> sessionIds = new HashSet<>();
    public interface WebProgressListener {
        void onProgress(long done, long total, long bytesPerSecond, String currentFile);
    }

    /** Internet Archive fallback: live speed, bytes fetched, file progress and the file in progress (null when idle). */
    private volatile long webRate, webBytes;
    private volatile String webFile;
    private volatile boolean webActive;
    private volatile AtomicLongArray webLiveProgress;
    private final List<String> torrentRelPaths;
    private final long[] torrentFileSizes;
    private final String packName;
    private final Map<String, Long> fileIndex;
    public final List<TcpEndpoint> testPeers = new ArrayList<>();

    private LibraryEngine(Context c) {
        appContext = c.getApplicationContext();
        byte[] torrentBytes;
        try (InputStream in = c.getAssets().open(TORRENT_ASSET)) { torrentBytes = readAll(in); }
        catch (IOException e) { throw new IllegalStateException(e); }
        ti = new TorrentInfo(torrentBytes);
        prefs = c.getSharedPreferences("library", Context.MODE_PRIVATE);
        // Earlier versions could leave sharing blocked after removing the last paused selection.
        if (pausedByUser() && verified().containsAll(selected())) setPausedByUser(false);
        saveDir = new File(prefs.getString("storagePath", c.getFilesDir().getAbsolutePath()));
        stateDir = new File(c.getFilesDir(), "engine");
        stateDir.mkdirs();
        resumeFile = new File(stateDir, "resume.dat");
        seedResumeFile = new File(stateDir, "seed-resume.dat");
        moveJournal = LibraryStorage.moveJournal(appContext, new File(stateDir, "move.journal"));
        moveRecoveryPending = !moveJournal.isClear();
        if (moveRecoveryPending) recoveryMessage = appContext.getString(R.string.recovery_initial);
        FileStorage fs = ti.files();
        int totalFiles = fs.numFiles();
        List<String> rels = new ArrayList<>(totalFiles);
        long[] allSizes = new long[totalFiles];
        packName = ti.name();
        String top = packName + "/";
        Map<String, Long> index = new java.util.LinkedHashMap<>();
        for (int i = 0; i < totalFiles; i++) {
            if (fs.padFileAt(i)) {
                rels.add(null);
                continue;
            }
            String rel = fs.filePath(i).substring(top.length());
            long sz = fs.fileSize(i);
            rels.add(rel);
            allSizes[i] = sz;
            index.put(rel, sz);
        }
        torrentRelPaths = java.util.Collections.unmodifiableList(rels);
        fileIndex = java.util.Collections.unmodifiableMap(index);
        torrentFileSizes = allSizes;
        catalog = ModuleCatalog.build(new ArrayList<>(index.keySet()), new ArrayList<>(index.values()));
        Map<String, Entry> d = Entry.bdecode(torrentBytes).dictionary();
        // libtorrent 2.1 keeps trackers and web seeds outside torrent_info; read them from the file.
        Set<String> t = new LinkedHashSet<>();
        if (d.containsKey("announce-list")) for (Entry tier : d.get("announce-list").list()) for (Entry u : tier.list()) t.add(u.string());
        if (d.containsKey("announce")) t.add(d.get("announce").string());
        trackers.addAll(t);
        if (d.containsKey("url-list")) {
            Entry ul = d.get("url-list");
            try { for (Entry u : ul.list()) webSeeds.add(u.string()); } catch (Exception e) { webSeeds.add(ul.string()); }
        }
        recoverInBackground();
    }

    /** InputStream.readAllBytes() is Android 13+; the app supports Android 8. */
    static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[1 << 16];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }

    // ---- logging ----

    public void addListener(Consumer<String> l) { listeners.add(l); }
    public void removeListener(Consumer<String> l) { listeners.remove(l); }

    public String latestMessage() { return latestMessage; }
    public String checkingModule() { return checkingModule; }

    void log(String s) {
        latestMessage = s;
        Log.i("EstudelyArk", s);
        for (Consumer<String> l : listeners) l.accept(s);
    }

    // ---- choices ----

    public Set<String> selected() { return new HashSet<>(prefs.getStringSet("selected", new HashSet<>())); }
    public Set<String> verified() { return new HashSet<>(prefs.getStringSet("verified", new HashSet<>())); }
    boolean isBookVerified(String path) { return catalog.coversBook(verified(), path); }

    /** A history row, search result or restored Activity can outlive a recheck or an SD-card move. */
    File readableBook(String path) {
        if (!isBookVerified(path) || !storageAvailable()) return null;
        return SubjectFiles.readable(packDir(), path, fileIndex.get(path));
    }

    /** Write the three related sets in one preference edit; older folder-only selections need no migration. */
    private SharedPreferences.Editor choices(Set<String> ids, Set<String> ready, Set<String> paused) {
        inventoryGeneration++;
        LibrarySelection.foldBooks(catalog, ids, ready);
        SharedPreferences.Editor edit = prefs.edit();
        if (ready.containsAll(ids)) edit.remove("pausedByUser").remove("pausedByLimit");
        for (String old : selected()) {
            if (!ids.contains(old)) edit.remove("progress:" + old).remove("failed:" + old);
        }
        return edit.putStringSet("selected", ids).putStringSet("verified", ready)
                .putStringSet("pausedModules", LibrarySelection.prunePaused(paused, ids, ready));
    }

    public synchronized void setSelected(Set<String> ids) {
        choices(new HashSet<>(ids), verified(), pausedModules()).apply();
        reprioritize();
    }

    /** Incomplete subjects the user paused one by one. They stay selected but are not downloaded. */
    public Set<String> pausedModules() { return new HashSet<>(prefs.getStringSet("pausedModules", new HashSet<>())); }
    /** Selected subjects that are not paused: what the torrent fetches and keeps. */
    public Set<String> active() { return LibrarySelection.active(selected(), pausedModules()); }
    /** Selected subjects still to download: not checked yet and not paused. */
    public Set<String> waiting() { return LibrarySelection.waiting(selected(), verified(), pausedModules()); }

    /**
     * Pauses or resumes one subject. A running session changes its file priorities on the spot. Pausing the last
     * subject still downloading counts as pausing downloads, so sharing and the time-limit resume leave it alone.
     */
    public synchronized void setModulePaused(String id, boolean paused) {
        if (catalog.find(id) == null) return;
        Set<String> set = pausedModules();
        if (paused) set.add(id); else set.remove(id);
        prefs.edit().putStringSet("pausedModules", LibrarySelection.prunePaused(set, selected(), verified())).apply();
        reprioritize();
        ModuleCatalog.Module m = catalog.find(id);
        if (paused && waiting().isEmpty() && !pausedModules().isEmpty()) setPausedByUser(true);
        log(m.id + (paused ? " paused" : " resumed"));
    }

    /** Resumes one subject while all downloads are paused; the other incomplete subjects stay paused. */
    public synchronized void resumeOnly(String id) {
        if (catalog.find(id) == null) return;
        prefs.edit().putStringSet("pausedModules", LibrarySelection.resumeOnly(id, selected(), verified())).apply();
        reprioritize();
        log(id + " resumed");
    }

    /** Resume all: clears every individual pause. */
    public synchronized void clearPausedModules() {
        prefs.edit().remove("pausedModules").apply();
        reprioritize();
    }

    /** Fixed by the worker that owns the session, not by whether another download is queued. */
    private Set<String> sessionSelection() {
        return uploadOnly ? LibrarySelection.sharing(selected(), verified()) : active();
    }

    private synchronized void reprioritize() {
        if (handle == null || stopping) return;
        sessionIds = sessionSelection();
        handle.prioritizeFiles(priorities(sessionIds));
    }

    /** Adds new downloads without dropping subjects already saved or queued. */
    public synchronized void addSelected(Set<String> additions) {
        Set<String> valid = new HashSet<>();
        for (String id : additions) if (catalog.find(id) != null) valid.add(id);
        Set<String> selected = selected(), ready = verified(), paused = pausedModules();
        // Starting new work after Pause all must not restart the old queue.
        if (pausedByUser()) paused.addAll(selected);
        paused.removeAll(valid);
        SharedPreferences.Editor edit = choices(LibrarySelection.add(selected, ready, valid), ready, paused);
        for (String id : valid) edit.putBoolean("failed:" + id, false);
        edit.apply();
        reprioritize();
    }

    /** Every non-pad file of the bundled torrent: pack-relative path to exact size. */
    public Map<String, Long> torrentIndex() {
        return fileIndex;
    }

    /** Invalidate before the first write, even if a repair is interrupted or leaves the selection unchanged. */
    synchronized void prepareImport() throws IOException {
        inventoryGeneration++;
        if (!invalidateResume().commit())
            throw new IOException("Could not reset saved download state before import");
    }

    private SharedPreferences.Editor invalidateResume() {
        return prefs.edit().remove("resumeFor").remove("seedResumeFor").putBoolean("recheckDisk", true);
    }

    /** True when nothing is using or moving the library, so an import may write into it. */
    public synchronized boolean importAllowed() {
        return !cleanupDeferred && storageAvailable() && !isRunning() && !DownloadService.isRunning()
                && !SeedJob.isActive() && !ImportService.isRunning() && !isRechecking()
                && !PackServerService.isRunning() && !LibraryMoveService.isRunning();
    }

    /**
     * Records subjects whose files an import has already written and hashed. Uses {@code commit()} because the
     * files are on disk before this runs: a crash after it must not make the next session re-download them.
     */
    public synchronized void markImported(Set<String> ids) {
        try {
            commitEdition(ids);
        } catch (IOException e) {
            android.util.Log.w("EstudelyArk", "could not save imported subjects", e);
        }
    }

    /** Publish a whole staged selection in one edit. The edition journal needs to see disk failures. */
    synchronized void commitEdition(Set<String> ids) throws IOException {
        Set<String> selected = selected();
        Set<String> verified = verified();
        for (String id : ids) {
            ModuleCatalog.Module m = catalog.find(id);
            if (m == null) continue;
            selected.add(id);
            verified.add(id);
        }
        SharedPreferences.Editor edit = choices(selected, verified, pausedModules());
        for (String id : ids) {
            if (!verified.contains(id)) continue;
            edit.remove("failed:" + id);
            edit.putLong("progress:" + id, catalog.find(id).bytes);
        }
        if (!edit.commit()) throw new IOException("Could not commit the saved library");
    }

    void cancelTransfers() {
        cancel = true;
        HttpURLConnection connection = webConnection;
        if (connection != null) connection.disconnect();
    }

    public boolean pausedByUser() { return prefs.getBoolean("pausedByUser", false); }
    public synchronized void setPausedByUser(boolean on) {
        prefs.edit().putBoolean("pausedByUser", on && !verified().containsAll(selected())).apply();
    }

    public boolean mobileDataAllowed() { return prefs.getBoolean("mobileData", false); }
    public void setMobileDataAllowed(boolean on) { prefs.edit().putBoolean("mobileData", on).apply(); }
    boolean waitingForNetwork() { return prefs.getBoolean("waitingForNetwork", false); }
    void setWaitingForNetwork(boolean on) { prefs.edit().putBoolean("waitingForNetwork", on).apply(); }

    /** Check the actual default route. A connected Wi-Fi network need not carry the VPN's traffic. */
    static DownloadNetwork network(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        return network(cm.getNetworkCapabilities(cm.getActiveNetwork()));
    }

    static DownloadNetwork network(NetworkCapabilities active) {
        if (active == null) return DownloadNetwork.OFFLINE;
        return DownloadNetwork.classify(active.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                active.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
                active.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                active.hasTransport(NetworkCapabilities.TRANSPORT_VPN));
    }

    /** Set when Android's foreground-service time limit stopped a download; cleared when it resumes or finishes. */
    public boolean pausedByLimit() { return prefs.getBoolean("pausedByLimit", false); }
    public void setPausedByLimit(boolean on) { prefs.edit().putBoolean("pausedByLimit", on).apply(); }

    public boolean sharingOn() { return prefs.getBoolean("sharing", false); }
    public void setSharing(boolean on) { prefs.edit().putBoolean("sharing", on).apply(); }
    /** Bytes this phone has uploaded to others, including sessions without saved resume data. */
    public long uploaded() { return prefs.getLong("uploaded", 0); }
    private void recordUpload() {
        TorrentStatus s = status();
        if (s != null && s.totalPayloadUpload() > 0)
            prefs.edit().putLong("uploaded", uploaded() + s.totalPayloadUpload()).apply();
    }

    static String selectionKey(Set<String> ids) { return String.join(",", new java.util.TreeSet<>(ids)); }

    /** Publish at one boundary. A failed subject may still contain independently checked books. */
    private synchronized void recordCheck(ModuleCatalog.Module module, boolean ok, Set<String> goodBooks) {
        Set<String> ids = selected(), ready = verified();
        if (!ids.contains(module.id)) return;
        if (ok) {
            ready.add(module.id);
        } else {
            ready.remove(module.id);
            if (!module.isBook()) {
                ready.removeIf(module::contains);
                ready.addAll(goodBooks);
                ids.addAll(goodBooks);
            }
        }
        SharedPreferences.Editor edit = choices(ids, ready, pausedModules());
        if (!ok) edit.remove("seedResumeFor").putBoolean("recheckDisk", true);
        edit.putBoolean("failed:" + module.id, !ok).apply();
    }

    /** Relative path inside the pack folder, or null for pad files. */
    String rel(int i) {
        return torrentRelPaths.get(i);
    }

    static boolean wanted(ModuleCatalog catalog, String rel, Set<String> ids) {
        if (rel == null || ids.isEmpty()) return false;
        for (String a : ModuleCatalog.ALWAYS) if (rel.equals(a)) return true;
        String folder = ModuleCatalog.folderOf(rel);
        return (folder != null && ids.contains(folder) && catalog.find(folder) != null) || catalog.coversBook(ids, rel);
    }

    boolean wanted(String rel, Set<String> ids) { return wanted(catalog, rel, ids); }

    Priority[] priorities(Set<String> ids) {
        Priority[] p = new Priority[torrentRelPaths.size()];
        for (int i = 0; i < p.length; i++) p[i] = wanted(rel(i), ids) ? Priority.DEFAULT : Priority.IGNORE;
        return p;
    }

    public File packDir() { return new File(saveDir, packName); }
    public File storageRoot() { return saveDir; }
    public String storageName() { return LibraryStorage.current(appContext, saveDir).name; }
    public boolean storageAvailable() {
        return !moving && !recovering && !moveRecoveryPending && LibraryStorage.available(appContext, saveDir);
    }
    public boolean isMoving() { return moving || recovering; }
    public boolean isRecovering() { return recovering; }
    public boolean moveNeedsRecovery() { return moveRecoveryPending; }
    boolean moveCleanupDeferred() { return cleanupDeferred; }
    public String recoveryMessage() { return recoveryMessage; }

    // A checked active tree is safe to read while its old volume is absent. Keep it unchanged
    // until we can compare both sides again; in particular, don't let a new move reuse the journal.
    private synchronized void recoveryResult(LibraryMover.Result result) {
        cleanupDeferred = result == LibraryMover.Result.DEFERRED;
        moveRecoveryPending = result == LibraryMover.Result.BLOCKED;
        recoveryMessage = cleanupDeferred ? appContext.getString(R.string.move_cleanup_deferred)
                : moveRecoveryPending ? appContext.getString(R.string.recovery_attention) : "";
        inventoryGeneration++;
    }

    /** Starts interrupted-move recovery away from the UI thread. Safe to call again when the user returns/reinserts a card. */
    public synchronized void recoverInBackground() {
        if ((!moveRecoveryPending && !cleanupDeferred) || recoveryScheduled || moving || ImportService.isRunning()
                || isRunning() || isRechecking() || PackServerService.isRunning() || SeedJob.isActive()) return;
        recoveryScheduled = true;
        new Thread(() -> {
            try {
                // A mount probe can itself block. Don't hide the checked library just to look for
                // its old card on every resume. Both pending states already exclude new writers.
                if (cleanupDeferred && !moveJournal.bothMounted()) return;
                if (!LibraryStorage.available(appContext, saveDir)) {
                    recoveryMessage = appContext.getString(R.string.recovery_storage, storageName());
                    return;
                }
                recovering = true;
                recoveryResult(LibraryMover.recover(moveJournal, packDir()));
            } catch (IOException e) {
                recoveryResult(LibraryMover.Result.BLOCKED);
                recoveryMessage = appContext.getString(R.string.recovery_error, e.getMessage());
            } finally {
                synchronized (LibraryEngine.this) {
                    recovering = false;
                    recoveryScheduled = false;
                }
                log("Library move: " + (recoveryMessage.isEmpty() ? "recovery complete" : recoveryMessage));
            }
        }, "library-move-recovery").start();
    }

    /**
     * Copies the complete pack to another app-owned storage root, verifies it, then switches this engine.
     * The caller supplies progress from a background thread. No torrent or sharing session may be active.
     */
    public void moveLibrary(File targetRoot, LibraryMover.Progress progress) throws IOException, InterruptedException {
        synchronized (this) {
            if (moving) throw new IllegalStateException(appContext.getString(R.string.move_wait));
            if (isRechecking()) throw new IllegalStateException(appContext.getString(R.string.check_wait));
            if (recovering || moveRecoveryPending || cleanupDeferred)
                throw new IllegalStateException(appContext.getString(R.string.move_recover_first));
            if (ImportService.isRunning()) throw new IllegalStateException(appContext.getString(R.string.import_wait));
            if (session != null || stopping || DownloadService.isRunning() || SeedJob.isActive()
                    || PackServerService.isRunning())
                throw new IllegalStateException(appContext.getString(R.string.pause_first));
            if (!LibraryStorage.available(appContext, saveDir))
                throw new IOException(appContext.getString(R.string.move_storage_needed, storageName()));
            LibraryStorage.Location target = LibraryStorage.current(appContext, targetRoot);
            if (!target.available) throw new IOException(appContext.getString(R.string.storage_offline, target.name));
            if (saveDir.getAbsolutePath().equals(targetRoot.getAbsolutePath()))
                throw new IOException(appContext.getString(R.string.move_same_storage, target.name));
            moving = true;
            inventoryGeneration++;
        }
        final File sourceRoot = saveDir;
        final boolean[] switched = {false};
        try {
            File from = packDir();
            if (!from.exists() && !from.mkdirs()) throw new IOException(appContext.getString(R.string.move_folder_error));
            File to = new File(targetRoot, ti.name());
            LibraryStorage.Location target = LibraryStorage.current(appContext, targetRoot);
            LibraryMover.Result result = LibraryMover.move(from, to, moveJournal, targetRoot.getUsableSpace(), target.removable, progress, () -> {
                // Resume data can contain the old save path. Drop it before the durable switch; a later download
                // simply checks the files at the new location. Failure here leaves the source active.
                if (resumeFile.exists() && !resumeFile.delete()) throw new IOException(appContext.getString(R.string.move_state_error));
                if (!invalidateResume().putString("storagePath", targetRoot.getAbsolutePath()).commit()) {
                    // A failed SharedPreferences commit still changes the in-memory map.
                    prefs.edit().putString("storagePath", sourceRoot.getAbsolutePath()).commit();
                    throw new IOException(appContext.getString(R.string.move_save_error));
                }
                saveDir = targetRoot;
                switched[0] = true;
                ReadingHistory.rewriteRoot(appContext, new File(sourceRoot, ti.name()).getAbsolutePath(),
                        new File(targetRoot, ti.name()).getAbsolutePath());
            });
            recoveryResult(result);
            if (moveRecoveryPending) throw new IOException(recoveryMessage);
            log(cleanupDeferred ? recoveryMessage : "Library moved to " + storageName());
        } catch (IOException | InterruptedException | RuntimeException e) {
            LibraryMover.Result result = LibraryMover.Result.BLOCKED;
            try {
                result = LibraryMover.recover(moveJournal, packDir());
            } catch (IOException cleanup) { e.addSuppressed(cleanup); }
            recoveryResult(result);
            if (switched[0] && (result == LibraryMover.Result.FINISHED || cleanupDeferred)) {
                log(cleanupDeferred ? recoveryMessage : "Library moved to " + storageName());
                return;
            }
            throw e;
        } finally {
            moving = false;
        }
    }

    // ---- session ----

    public synchronized boolean isRunning() { return session != null || stopping; }

    void start() { start(false); }
    void startSharing() { start(true); }

    private synchronized void start(boolean sharing) {
        if (session != null || stopping || webActive) return;
        if (ImportService.isRunning()) { log("Wait for the import to finish"); return; }
        if (isMoving()) { log("Wait for the library move to finish"); return; }
        if (moveRecoveryPending || cleanupDeferred) { log(recoveryMessage); return; }
        if (!LibraryStorage.available(appContext, saveDir)) {
            log(storageName() + " is unavailable. Reinsert it to use your library; no files were deleted");
            return;
        }
        uploadOnly = sharing;
        boolean webOnly = BuildConfig.DEBUG && testWebSeedOnly;
        SettingsPack s = new SettingsPack();
        s.setEnableDht(!webOnly && AppSettings.dht(appContext));
        s.setBoolean(settings_pack.bool_types.enable_lsd.swigValue(), !webOnly);
        session = new SessionManager();
        boolean started = false;
        try {
            started = startSession(webOnly, s);
        } finally {
            if (!started) {
                SessionManager failedSession = session;
                handle = null;
                session = null;
                if (failedSession != null) {
                    try {
                        failedSession.stop();
                    } catch (RuntimeException e) {
                        Log.w("EstudelyArk", "Could not close the failed download session", e);
                    }
                }
            }
        }
        if (!started) log("Could not add the torrent");
    }

    private boolean startSession(boolean webOnly, SettingsPack s) {
        SessionManager owner = session;
        owner.addListener(new AlertListener() {
            @Override public int[] types() { return null; }
            @Override public void alert(Alert<?> a) {
                if (a instanceof SaveResumeDataAlert) writeResume(owner, ((SaveResumeDataAlert) a).params());
            }
        });
        // POSIX disk I/O: no disk/hash thread pool. With libtorrent's default (mmap, threaded) back end the app
        // aborted seconds into hashing (Scudo "invalid chunk state", two pool threads freeing the same address;
        // Pixel 9a and emulator, 17 Nov).
        SessionParams sp = new SessionParams(s);
        sp.setPosixDiskIO();
        session.start(sp);
        // SessionManager.download ORs flags into the defaults. Keep the session paused until we
        // have also cleared AUTO_MANAGED, which otherwise lets libtorrent leave upload mode.
        if (uploadOnly) session.pause();
        Set<String> ids = sessionSelection();
        if (ids.isEmpty()) return false;
        sessionIds = ids;
        // Resume data carries the file priorities it was saved with, and libtorrent applies them after our
        // prioritizeFiles call (seen on a Pixel: four new modules ignored, the old Food-only selection "100%").
        // So resume data saved for a different selection is dropped; the check from disk takes seconds.
        boolean recheck = prefs.getBoolean("recheckDisk", false);
        String key = selectionKey(ids);
        File resume = !recheck && resumeFile.isFile() && key.equals(prefs.getString("resumeFor", "")) ? resumeFile : null;
        // After an import the next *download* must still check disk. A sharing job can reuse its
        // own checked pieces, but an upload-only mode or a shorter selection must never leak back.
        if (uploadOnly && seedResumeFile.isFile() && key.equals(prefs.getString("seedResumeFor", "")))
            resume = seedResumeFile;
        if (resume != seedResumeFile && prefs.contains("seedResumeFor")
                && !prefs.edit().remove("seedResumeFor").commit())
            throw new IllegalStateException("Could not reset sharing state");
        if (!uploadOnly && resume == null && (recheck || resumeFile.isFile())) {
            if (resumeFile.isFile() && !resumeFile.delete()) log("Ignoring stale resume data");
            prefs.edit().remove("resumeFor").putBoolean("recheckDisk", false).apply();
            log("Checking the files already on this phone");
        }
        Priority[] prio = priorities(ids);
        List<TcpEndpoint> peers = BuildConfig.DEBUG && !webOnly && !uploadOnly ? testPeers : new ArrayList<>();
        session.download(ti, saveDir, resume, prio, peers,
                uploadOnly ? TorrentFlags.UPLOAD_MODE : new torrent_flags_t());
        handle = session.find(ti.infoHashes().getBest());
        if (handle == null) return false;
        if (uploadOnly) {
            handle.unsetFlags(TorrentFlags.AUTO_MANAGED);
            handle.setFlags(TorrentFlags.UPLOAD_MODE);
        }
        handle.prioritizeFiles(prio); // resume data can carry an older selection
        if (!webOnly) for (String u : trackers) handle.swig().add_tracker(new announce_entry(u));
        // No add_url_seed: libtorrent4j's bundled OpenSSL fails on Android ("asio.ssl init fail") and, worse,
        // crashed the app (Scudo "invalid chunk state", double free inside OpenSSL on libtorrent's network
        // thread; emulator and Pixel 9a, 17 Nov). The web seed is fetched with Android's HTTPS instead
        // (fetchFromWebSeed). All trackers are UDP, so libtorrent never needs TLS.
        // Older resume data still lists the web seed, so remove it explicitly.
        for (String u : webSeeds) handle.swig().remove_url_seed(u);
        handle.resume();
        if (uploadOnly) session.resume();
        if (!webOnly) handle.forceReannounce();
        log("Connecting to other copies of the library (" + ids.size() + " part(s) selected)" + (webOnly ? " (TEST: web seed only)" : ""));
        return true;
    }

    public void stop() {
        SessionManager toStop;
        java.util.concurrent.CountDownLatch written, finished;
        synchronized (this) {
            if (stopping) {
                toStop = null;
                written = null;
                finished = stopFinished;
            } else {
                if (session == null) return;
                stopping = true;
                stopFinished = finished = new java.util.concurrent.CountDownLatch(1);
                resumeWritten = written = new java.util.concurrent.CountDownLatch(1);
                toStop = session;
                try {
                    recordUpload();
                    // A shorter, upload-only selection must not overwrite download progress or
                    // save upload-mode flags into the next foreground download's resume file.
                    if (!uploadOnly) rememberProgress();
                    if (!saveResume()) written.countDown();
                } catch (RuntimeException e) {
                    written.countDown();
                    Log.w("EstudelyArk", "Could not save download state", e);
                }
            }
        }
        if (toStop == null) {
            try { finished.await(10, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            return;
        }
        // Do not hold the engine monitor during this wait: the UI still needs status and progress.
        try { written.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        synchronized (this) {
            handle = null;
            session = null;
        }
        try {
            toStop.stop();
        } catch (RuntimeException e) {
            log("Could not close the download session: " + e.getMessage());
        } finally {
            synchronized (this) { stopping = false; }
            finished.countDown();
        }
        log("Stopped");
    }

    public synchronized TorrentStatus status() { return handle == null ? null : handle.status(); }

    static long mergeFileProgress(long baseBytes, long fetchedBytes, long fileSize) {
        return Math.max(0, Math.min(fileSize, Math.max(baseBytes, fetchedBytes)));
    }

    static long[] sumModuleProgress(List<ModuleCatalog.Module> mods, List<String> relPaths, long[] fileSizes, long[] fileProgress) {
        long[] out = new long[mods.size()];
        Map<String, Integer> positions = new java.util.HashMap<>();
        for (int k = 0; k < mods.size(); k++) positions.put(mods.get(k).id, k);
        int n = Math.min(relPaths.size(), Math.min(fileSizes.length, fileProgress.length));
        for (int i = 0; i < n; i++) {
            String r = relPaths.get(i);
            if (r == null) continue;
            long done = Math.max(0, Math.min(fileSizes[i], fileProgress[i]));
            Integer subject = positions.get(ModuleCatalog.folderOf(r)), book = positions.get(r);
            if (subject != null) out[subject] += done;
            if (book != null) out[book] = done;
        }
        return out;
    }

    static long[] sumWantedProgress(ModuleCatalog catalog, Set<String> pending, List<String> relPaths, long[] fileSizes, long[] fileProgress) {
        long[] out = new long[2];
        int n = Math.min(relPaths.size(), Math.min(fileSizes.length, fileProgress.length));
        for (int i = 0; i < n; i++) {
            String r = relPaths.get(i);
            if (r == null || ModuleCatalog.folderOf(r) == null || !wanted(catalog, r, pending)) continue;
            out[0] += Math.max(0, Math.min(fileSizes[i], fileProgress[i]));
            out[1] += Math.max(0, fileSizes[i]);
        }
        return out;
    }

    private synchronized long[] currentFileProgress() {
        if (handle != null && !uploadOnly) return handle.fileProgress();
        AtomicLongArray live = webLiveProgress;
        if (!webActive || live == null) return null;
        long[] prog = new long[live.length()];
        for (int i = 0; i < prog.length; i++) prog[i] = live.get(i);
        return prog;
    }

    /** Last checked torrent bytes, live when running (torrent or web seed) and retained across pause/restart. */
    private synchronized long[] moduleDone(List<ModuleCatalog.Module> mods) {
        return moduleDone(mods, verified());
    }

    private long[] moduleDone(List<ModuleCatalog.Module> mods, Set<String> ready) {
        long[] prog = currentFileProgress();
        if (prog == null) {
            long[] out = new long[mods.size()];
            for (int k = 0; k < mods.size(); k++) {
                ModuleCatalog.Module m = mods.get(k);
                out[k] = ready.contains(m.id) ? m.bytes : Math.max(0, Math.min(m.bytes, prefs.getLong("progress:" + m.id, 0)));
            }
            return out;
        }
        long[] out = sumModuleProgress(mods, torrentRelPaths, torrentFileSizes, prog);
        if (webActive) {
            for (int k = 0; k < mods.size(); k++) {
                ModuleCatalog.Module m = mods.get(k);
                if (ready.contains(m.id)) out[k] = m.bytes;
            }
        }
        return out;
    }

    private synchronized void rememberProgress() {
        if (handle == null && !webActive) return;
        List<ModuleCatalog.Module> modules = catalog.selection(selected());
        long[] done = moduleDone(modules);
        SharedPreferences.Editor edit = prefs.edit();
        for (int k = 0; k < done.length; k++) edit.putLong("progress:" + modules.get(k).id, done[k]);
        edit.apply();
    }

    /** Drops the "verified" mark of selected modules that libtorrent finds incomplete on disk (files deleted or damaged). */
    public synchronized void unverifyIncomplete() {
        if (handle == null || !storageAvailable()) return;
        List<ModuleCatalog.Module> modules = catalog.selection(verified());
        long[] progress = handle.fileProgress(TorrentHandle.PIECE_GRANULARITY);
        if (progress.length != torrentFileSizes.length) return;
        long[] done = sumModuleProgress(modules, torrentRelPaths, torrentFileSizes, progress);
        for (int k = 0; k < done.length; k++) {
            ModuleCatalog.Module m = modules.get(k);
            if (done[k] >= m.bytes) continue;
            // These books were previously signed and checked as part of m. Only retain those
            // for which libtorrent still has every piece. Maps have no independent book entries.
            Set<String> keep = new HashSet<>();
            if (!m.isBook()) for (int i = 0; i < progress.length; i++) {
                String path = rel(i);
                if (path != null && m.contains(path) && ModuleCatalog.isBookPath(path)
                        && progress[i] == torrentFileSizes[i]) keep.add(path);
            }
            recordCheck(m, false, keep);
            log(m.id + " is incomplete on disk; it will be downloaded and checked again");
        }
    }

    /** One view of the choices and native status, shared across all subjects in a refresh. */
    final class Subjects {
        final Set<String> selected = selected(), verified = verified(), paused = pausedModules();
        final long generation = inventoryGeneration;
        final File pack = packDir();
        final List<ModuleCatalog.Module> modules = catalog.selection(selected);
        final String checking = checkingModule;
        final boolean checkingTorrent, downloading;

        private Subjects() {
            TorrentStatus torrent = status();
            TorrentStatus.State phase = torrent == null ? null : torrent.state();
            checkingTorrent = phase == TorrentStatus.State.CHECKING_FILES
                    || phase == TorrentStatus.State.CHECKING_RESUME_DATA;
            downloading = (isRunning() || webActive) && DownloadService.isRunning();
        }

        /** Include old failed checks so an already affected library can recover without redownloading. */
        Set<String> recheckable() {
            Set<String> ids = new HashSet<>(verified);
            for (ModuleCatalog.Module m : modules) {
                if (!verified.contains(m.id) && prefs.getBoolean("failed:" + m.id, false)) ids.add(m.id);
            }
            // A failed subject can have many good books. Its check already covers each of them.
            ids.removeIf(id -> {
                ModuleCatalog.Module m = catalog.find(id);
                return m != null && m.isBook() && ids.contains(m.folder);
            });
            return ids;
        }

        State state(ModuleCatalog.Module m) {
            if (!selected.contains(m.id)) return State.NOT_SELECTED;
            if (verified.contains(m.id)) return State.READY;
            if (m.id.equals(checking)) return State.CHECKING;
            if (paused.contains(m.id)) return State.PAUSED;
            if (checkingTorrent) return State.CHECKING;
            if (prefs.getBoolean("failed:" + m.id, false)) return State.FAILED;
            return downloading ? State.DOWNLOADING : State.QUEUED;
        }

        long[] progress() {
            synchronized (LibraryEngine.this) { return moduleDone(modules, verified); }
        }
    }

    synchronized Subjects subjects() { return new Subjects(); }

    public State state(ModuleCatalog.Module m) { return subjects().state(m); }

    /** Progress for pending work, excluding saved books and the shared metadata, like Downloads. */
    public synchronized long[] wantedProgress() {
        long[] prog = currentFileProgress();
        if (prog == null) return new long[2];
        return sumWantedProgress(catalog, waiting(), torrentRelPaths, torrentFileSizes, prog);
    }

    /** Use checked pieces, not totalWanted, which can still reflect an old resume selection. */
    public synchronized boolean allWantedDone() {
        return handle != null && allWantedDone(handle.fileProgress(TorrentHandle.PIECE_GRANULARITY));
    }

    private boolean allWantedDone(long[] prog) {
        Set<String> ids = uploadOnly ? sessionIds : active();
        if (prog.length != torrentFileSizes.length) return false;
        boolean any = false;
        for (int i = 0; i < prog.length; i++) {
            if (!wanted(rel(i), ids)) continue;
            any = true;
            if (prog[i] < torrentFileSizes[i]) return false;
        }
        return any;
    }

    private boolean saveResume() {
        if (handle == null || !handle.isValid()) return false;
        if (uploadOnly && !allWantedDone()) return false;
        resumeSelection = selectionKey(sessionIds);
        handle.saveResumeData();
        return true;
    }

    private void writeResume(SessionManager owner, AddTorrentParams p) {
        java.util.concurrent.CountDownLatch written;
        synchronized (this) {
            if (session != owner || !stopping) return;
            written = resumeWritten;
        }
        File tmp = null;
        try {
            tmp = File.createTempFile("resume", ".tmp", stateDir);
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                out.write(AddTorrentParams.writeResumeDataBuf(p));
                out.getFD().sync();
            }
            synchronized (this) {
                // stop() may have timed out while the write was in progress.
                if (session != owner || resumeWritten != written) return;
                if (!tmp.renameTo(uploadOnly ? seedResumeFile : resumeFile)) throw new IOException("rename failed");
                tmp = null;
                prefs.edit().putString(uploadOnly ? "seedResumeFor" : "resumeFor", resumeSelection).apply();
            }
        } catch (Exception e) { log("Could not save resume data: " + e); }
        finally {
            if (tmp != null && !tmp.delete()) log("Could not remove temporary resume data");
            written.countDown();
        }
    }

    // ---- web seed fallback ----

    /**
     * libtorrent4j's HTTPS web-seed connections fail on Android ("asio.ssl init fail", its bundled OpenSSL), so
     * when no peer delivers, fetch each wanted file that libtorrent doesn't already have from the web seed with
     * Android's HTTPS. Downloads resume in "<file>.part"; only a signed-hash match replaces the original
     * atomically. Files are never swapped under a live torrent: libtorrent4j 2.1 crashed (heap corruption in
     * its hashing thread) re-checking files replaced while the torrent was paused. So the session stops first and
     * the resume data is deleted; the restart then checks everything on disk from scratch, which also picks up
     * files fetched before a crash or kill instead of downloading them again.
     */
    static String seedUrl(String base, String path) {
        StringBuilder url = new StringBuilder(base);
        for (String seg : path.split("/")) url.append(android.net.Uri.encode(seg)).append('/');
        url.setLength(url.length() - 1);
        return url.toString();
    }

    private void reportWebProgress(WebProgressListener listener) {
        if (listener == null) return;
        long[] wp = wantedProgress();
        listener.onProgress(wp[0], wp[1], webRate, webFile);
    }

    public int fetchFromWebSeed() throws Exception { return fetchFromWebSeed(null); }

    public int fetchFromWebSeed(WebProgressListener listener) throws Exception {
        if (webSeeds.isEmpty()) return 0;
        long[] pieces, baseProg;
        synchronized (this) {
            if (handle == null || stopping || uploadOnly) return 0;
            // Use checked pieces to decide what is missing, but keep partial-block progress for the UI.
            pieces = handle.fileProgress(TorrentHandle.PIECE_GRANULARITY);
            if (pieces.length != torrentFileSizes.length) return 0;
            baseProg = handle.fileProgress();
        }
        String base = webSeeds.get(0);
        if (!base.endsWith("/")) base += "/";
        Set<String> ids = active();
        List<Integer> todo = new ArrayList<>();
        for (int i = 0; i < torrentFileSizes.length; i++)
            if (wanted(rel(i), ids) && pieces[i] < torrentFileSizes[i]) todo.add(i);
        if (todo.isEmpty()) return 0;
        if (cancel) throw new InterruptedException("cancelled");
        PackImport.Manifest target = EditionPlan.CURRENT.target(appContext.getAssets()::open, torrentIndex());
        // Probe first, so an unreachable web seed (offline, or the item withdrawn: archive.org answered 403
        // on 17 Nov) doesn't cost a session restart and a full re-check.
        HttpURLConnection probe = (HttpURLConnection) new URL(seedUrl(base, packName + "/" + rel(todo.get(0)))).openConnection();
        probe.setConnectTimeout(20000);
        probe.setReadTimeout(20000);
        probe.setUseCaches(false);
        probe.setRequestProperty("Accept-Encoding", "identity");
        probe.setRequestProperty("Range", "bytes=0-0");
        webConnection = probe;
        try {
            if (cancel) throw new InterruptedException("cancelled");
            WebSeedFetch.responseOffset(probe, 0, torrentFileSizes[todo.get(0)], true);
        } catch (IOException e) {
            if (cancel) throw new InterruptedException("cancelled");
            throw e;
        } finally {
            probe.disconnect();
            if (webConnection == probe) webConnection = null;
        }
        if (cancel) throw new InterruptedException("cancelled");
        AtomicLongArray live = new AtomicLongArray(torrentFileSizes.length);
        for (int k = 0; k < torrentFileSizes.length; k++) {
            long val = Math.max(0, Math.min(torrentFileSizes[k], k < baseProg.length ? baseProg[k] : 0));
            live.set(k, val);
        }
        for (int i : todo) {
            File part = new File(packDir(), rel(i) + ".part");
            if (part.isFile() && part.length() <= torrentFileSizes[i]) {
                live.set(i, mergeFileProgress(i < baseProg.length ? baseProg[i] : 0, part.length(), torrentFileSizes[i]));
            }
        }
        stop();
        int fetched = 0;
        webRate = 0;
        synchronized (this) {
            if (isRunning() || webActive) throw new IOException("Torrent still stopping");
            inventoryGeneration++;
            webLiveProgress = live;
            webActive = true;
        }
        try {
            if (cancel) throw new InterruptedException("cancelled");
            if (!invalidateResume().commit())
                throw new IOException("Could not reset saved download state before web seed fetch");
            if (resumeFile.exists() && !resumeFile.delete()) log("Could not delete resume data");
            WebSeedFetch batch = new WebSeedFetch(packDir(), () -> cancel, c -> webConnection = c, this::log, Thread::sleep);
            reportWebProgress(listener);
            for (int i : todo) {
                if (cancel) throw new InterruptedException("cancelled");
                // Subjects paused after the fetch began are skipped; a partial ".part" file stays for later.
                if (!wanted(rel(i), active())) continue;
                String path = rel(i);
                webFile = new File(path).getName();
                long size = torrentFileSizes[i];
                long baseFileBytes = i < baseProg.length ? baseProg[i] : 0;
                URL url = new URL(seedUrl(base, packName + "/" + path));
                PackImport.Entry entry = WebSeedFetch.expected(target, path, size);
                try {
                    batch.fetch(entry, () -> (HttpURLConnection) url.openConnection(), new WebSeedFetch.Progress() {
                        private long windowStart, windowBytes;

                        @Override public void checkActive() throws IOException {
                            if (!wanted(path, active())) throw new SkipFile();
                            if (isRunning()) throw new IOException("Torrent is running");
                        }

                        @Override public void update(long position, int received) throws IOException {
                            live.set(i, mergeFileProgress(baseFileBytes, position, size));
                            webBytes += received;
                            windowBytes += received;
                            long now = System.currentTimeMillis();
                            if (received == 0 || position == size) {
                                webRate = 0;
                                windowStart = now;
                                windowBytes = 0;
                            } else if (now - windowStart >= 1000) {
                                webRate = windowBytes * 1000 / (now - windowStart);
                                windowStart = now;
                                windowBytes = 0;
                                reportWebProgress(listener);
                                checkActive();
                            }
                        }
                    });
                } catch (SkipFile paused) {
                    log("Paused " + webFile);
                    continue;
                }
                live.set(i, size);
                // The web worker has already re-read and authenticated this file before its
                // atomic rename. A long or stalled next request shouldn't hide a finished book.
                ModuleCatalog.Module book = catalog.find(path);
                if (book != null && book.isBook() && storageAvailable() && waiting().contains(path))
                    recordCheck(book, true, java.util.Collections.emptySet());
                rememberProgress();
                reportWebProgress(listener);
                log(String.format(java.util.Locale.ROOT, "Web seed: fetched %s (%.1f MB)", rel(i), size / 1e6));
                fetched++;
            }
        } finally {
            rememberProgress();
            synchronized (this) {
                webActive = false;
                webLiveProgress = null;
            }
            webFile = null;
            webRate = 0;
            if (!cancel) start(); // no resume data; cancellation must not restart a paused download
        }
        return fetched;
    }

    /** Thrown inside a web-seed read when the file's subject was paused; never escapes fetchFromWebSeed. */
    private static final class SkipFile extends IOException {}

    // ---- live numbers for the Downloads screen and the notification ----

    /** One reading of the transfer: speeds in bytes per second, peer counts, DHT nodes, web-seed fallback. */
    public static final class Metrics {
        public long downRate, upRate, sessionDown, sessionUp, dhtNodes, webRate, webBytes;
        public int peers, seeds, connections, knownPeers, knownSeeds;
        /** True when libtorrent is connected (a session exists). */
        public boolean torrent;
        /** File being fetched from the Internet Archive, or null. */
        public String webFile;
    }

    public synchronized Metrics metrics() {
        Metrics m = new Metrics();
        m.webFile = webFile;
        m.webRate = webFile != null ? webRate : 0;
        m.webBytes = webBytes;
        if (handle == null || session == null) return m;
        TorrentStatus s = handle.status();
        m.torrent = true;
        m.downRate = s.downloadPayloadRate();
        m.upRate = s.uploadPayloadRate();
        m.sessionDown = s.totalPayloadDownload();
        m.sessionUp = s.totalPayloadUpload();
        m.peers = s.numPeers();
        m.seeds = s.numSeeds();
        m.connections = s.numConnections();
        m.knownPeers = s.listPeers();
        m.knownSeeds = s.listSeeds();
        try { m.dhtNodes = session.dhtNodes(); } catch (RuntimeException ignored) {}
        return m;
    }

    // ---- verification ----

    boolean isRechecking() { return recheck.isRunning(); }

    /** Workers clear their running flags after library I/O. */
    synchronized LibraryRecheck.Job beginRecheck() {
        return recheck.tryStart(cleanupDeferred || !storageAvailable() || LibraryMoveService.isRunning()
                || DownloadService.isRunning() || ImportService.isRunning()
                || SeedJob.isActive() || PackServerService.isRunning() || isRunning());
    }

    /** Returns {good, failed}, or null if cancelled or unable to read the storage/metadata. */
    int[] recheckLibrary(LibraryRecheck.Job job) {
        Set<String> saved = subjects().recheckable();
        try {
            int[] result = verifyBatch(saved, null, () -> job.isCancelled() || Thread.currentThread().isInterrupted(), m -> {});
            if (result[0] > 0 && result[0] == saved.size() && result[1] == 0 && !job.isCancelled())
                prefs.edit().putLong("lastFullCheck", System.currentTimeMillis()).apply();
            return result;
        } catch (Exception e) {
            if (!job.isCancelled()) log("Library check interrupted: " + e.getMessage());
            return null;
        }
    }

    /** Only hash completed selections. A failed hash is retried after new pieces or a new session. */
    boolean verifyDownloads(Set<String> attempted, BooleanSupplier stopping, Consumer<ModuleCatalog.Module> checking)
            throws Exception {
        Set<String> complete = new LinkedHashSet<>();
        synchronized (this) {
            if (handle == null) return false;
            List<ModuleCatalog.Module> pending = catalog.selection(waiting());
            long[] pieces = handle.fileProgress(TorrentHandle.PIECE_GRANULARITY);
            if (pieces.length != torrentFileSizes.length) return false;
            long[] done = sumModuleProgress(pending, torrentRelPaths, torrentFileSizes, pieces);
            for (int i = 0; i < done.length; i++) {
                ModuleCatalog.Module m = pending.get(i);
                if (done[i] == m.bytes) complete.add(m.id);
            }
        }
        attempted.retainAll(complete);
        complete.removeAll(attempted);
        verifyBatch(complete, attempted, () -> cancel || stopping.getAsBoolean(), checking);
        // The selection can grow, or more files can finish, while we are hashing a large book.
        synchronized (this) {
            return attempted.containsAll(waiting()) && allWantedDone();
        }
    }

    /** Local metadata can be absent, corrupt or still downloading. Use the pinned signed copy in
     * the app, then hash the actual content on the current volume. I/O failures are not bad hashes. */
    private int[] verifyBatch(Set<String> ids, Set<String> attempted, BooleanSupplier cancelled,
                              Consumer<ModuleCatalog.Module> checking) throws Exception {
        if (cancelled.getAsBoolean()) throw new InterruptedException("cancelled");
        if (ids.isEmpty()) return new int[2];
        boolean rechecking = attempted == null;
        File dir = packDir();
        if (!storageAvailable() || !dir.isDirectory() || java.nio.file.Files.isSymbolicLink(dir.toPath()))
            throw new IOException("Library unavailable");
        PackImport.Manifest manifest = EditionPlan.CURRENT.target(appContext.getAssets()::open, fileIndex);
        byte[] buffer = new byte[1 << 20];
        int good = 0, failed = 0;
        try {
            for (ModuleCatalog.Module m : catalog.selection(ids)) {
                if (cancelled.getAsBoolean()) throw new InterruptedException("cancelled");
                if (!rechecking && !waiting().contains(m.id)) continue;
                checkingModule = m.id;
                checking.accept(m);
                Set<String> books = new HashSet<>();
                List<PackImport.Entry> entries = manifest.filesFor(m);
                if (entries.isEmpty() || entries.size() != m.files) throw new IOException("Incomplete file list");
                int bad = 0;
                for (PackImport.Entry entry : entries) {
                    if (cancelled.getAsBoolean()) throw new InterruptedException("cancelled");
                    File f = SubjectFiles.forCheck(dir, entry.path, entry.bytes);
                    if (f == null || !sha256(f, cancelled, buffer).equals(entry.sha256)) {
                        bad++;
                        log("Verify: bad or missing " + entry.path);
                    } else {
                        if (ModuleCatalog.isBookPath(entry.path)) books.add(entry.path);
                        SubjectFiles.removeVerifiedStage(dir, entry.path);
                    }
                }
                synchronized (this) {
                    if (cancelled.getAsBoolean()) throw new InterruptedException("cancelled");
                    if (!dir.equals(packDir()) || !storageAvailable() || !dir.isDirectory())
                        throw new IOException("Library unavailable");
                    if (!rechecking && !waiting().contains(m.id)) continue;
                    recordCheck(m, bad == 0, books);
                    if (!rechecking) attempted.add(m.id);
                }
                if (bad == 0) good++;
                else failed++;
                log(m.id + ": signed check of " + entries.size() + " file(s): "
                        + (bad == 0 ? "all good" : bad + " damaged or missing. Download again to repair"));
            }
            if (rechecking && !cancelled.getAsBoolean()) repairMetadata(dir, manifest);
            return new int[]{good, failed};
        } finally {
            checkingModule = null;
        }
    }

    /** Rechecks are exclusive. Restore missing local sharing metadata only from the pinned APK
     * and invalidate any stale resume data before writing. Low space must not hide checked books. */
    private void repairMetadata(File dir, PackImport.Manifest manifest) {
        try {
            for (String path : ModuleCatalog.ALWAYS) {
                File local = SubjectFiles.readable(dir, path, fileIndex.get(path));
                byte[] signed = path.equals("MANIFEST.tsv") ? manifest.bytes
                        : manifest.signature.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                if (local != null && java.util.Arrays.equals(java.nio.file.Files.readAllBytes(local.toPath()), signed))
                    continue;
                if (!storageAvailable() || !dir.equals(packDir()) || !dir.isDirectory() || isRunning()) return;
                prepareImport();
                PackImport.writeManifestFiles(manifest, dir);
                break;
            }
        } catch (IOException unavailable) {
            log("Could not restore the local file list: " + unavailable.getMessage());
        }
    }

    static String sha256(File f) throws Exception { return sha256(f, () -> false, new byte[1 << 20]); }

    private static String sha256(File f, BooleanSupplier cancelled, byte[] buf) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            while (!cancelled.getAsBoolean()) {
                int n = in.read(buf);
                if (n < 0) break;
                md.update(buf, 0, n);
            }
        }
        if (cancelled.getAsBoolean()) throw new InterruptedException("cancelled");
        return PackImport.hex(md.digest());
    }

    /** Free bytes on the storage that currently holds the library. */
    public long allocatableBytes() {
        try {
            android.os.storage.StorageManager sm = appContext.getSystemService(android.os.storage.StorageManager.class);
            return sm.getAllocatableBytes(sm.getUuidForPath(saveDir));
        } catch (Exception e) {
            return saveDir.getUsableSpace();
        }
    }

    /** Bytes still to download for the given selection (files libtorrent doesn't have yet). */
    public synchronized long bytesStillNeeded(Set<String> ids) {
        File dir = packDir();
        long[] prog = handle != null ? handle.fileProgress() : null;
        long need = 0;
        for (int i = 0; i < torrentFileSizes.length; i++) {
            if (!wanted(rel(i), ids)) continue;
            long size = torrentFileSizes[i];
            long have = prog != null ? prog[i] : (new File(dir, rel(i)).length() == size ? size : 0);
            need += size - have;
        }
        return need;
    }

    /** Discover unfinished imports and removals even when they never recorded a selection or progress. */
    Map<String, Long> leftoverSubjects() {
        return SubjectFiles.leftovers(packDir(), catalog, torrentRelPaths, selected());
    }

    long stageBytes() {
        try { return SubjectFiles.stages(packDir(), catalog, torrentRelPaths, false); }
        catch (IOException unavailable) { return 0; }
    }

    synchronized boolean discardStages(LibrarySnapshot shown, long shownBytes) throws IOException {
        if (!unchangedAndIdle(shown) || shownBytes != stageBytes()) return false;
        SubjectFiles.stages(shown.pack, catalog, torrentRelPaths, true);
        return true;
    }

    synchronized boolean discardPhonePartials(LibrarySnapshot shown, long shownBytes) throws IOException {
        if (!unchangedAndIdle(shown) || shownBytes != PackImport.partialBytes(shown.pack)) return false;
        PackImport.clearPartials(shown.pack);
        return true;
    }

    private boolean unchangedAndIdle(LibrarySnapshot shown) {
        return shown.generation == inventoryGeneration && shown.pack.equals(packDir())
                && shown.selected.equals(selected()) && shown.verified.equals(verified()) && importAllowed();
    }

    /**
     * A completed subject replaces the saved book IDs that a pending upgrade must protect.
     * Compare the state used for the labels before changing anything, including in bulk. A null
     * result means the user must review a new selection. The worker holds the lock through deletion.
     */
    synchronized List<String> removeModules(LibrarySnapshot shown, List<ModuleCatalog.Module> chosen) {
        if (!unchangedAndIdle(shown)) return null;
        List<String> removed = new ArrayList<>();
        for (ModuleCatalog.Module module : chosen) {
            if (Thread.currentThread().isInterrupted()) break;
            try {
                removeModule(module);
                removed.add(module.id);
            } catch (IOException | IllegalStateException e) {
                Log.w("EstudelyArk", "Removal stopped at " + module.id, e);
                break;
            }
        }
        return removed;
    }

    private void removeModule(ModuleCatalog.Module module) throws IOException {
        if (!storageAvailable()) throw new IOException(storageName() + " is unavailable");
        ModuleCatalog.Module m = catalog.find(module.id);
        if (m == null) throw new IllegalArgumentException("Unknown subject");
        if (ImportService.isRunning()) throw new IllegalStateException("Wait for the import to finish");
        if (isRechecking() || session != null || stopping || DownloadService.isRunning() || SeedJob.isActive()
                || PackServerService.isRunning())
            throw new IllegalStateException("Pause downloads and stop sharing before removing a subject");
        Set<String> ids = selected();
        ids.remove(m.id);
        setSelected(ids);
        if (!invalidateResume().remove("progress:" + m.id).remove("failed:" + m.id).commit())
            throw new IOException("Could not reset saved download state before removal");
        SubjectFiles.remove(packDir(), torrentRelPaths, m, ids);
        log("Removed " + m.id + " from this phone");
    }
}
