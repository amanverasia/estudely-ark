package cc.esdy.ark;

import cc.esdy.ark.ui.ArkUi;
import cc.esdy.ark.ui.BackCompat;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** The signed v1 map and search stay in the viewer. Permission, personal pins and distances stay native. */
public class MapActivity extends WebReaderActivity {
    private static final String FOLDER = Readiness.MAP;
    private static final int GPS_PERMISSION = 194;
    private final ExecutorService disk = Executors.newSingleThreadExecutor();
    private final LibrarySearchWork checking = new LibrarySearchWork(disk, this::runOnUiThread);
    private File directory;
    private SavedPlaces saved;
    private Map<String, String> kinds;
    private AlertDialog dialog;
    private TextView measure, gpsStatus;
    private LinearLayout measuring, gpsRow;
    private MapPoint start;
    private MapGps gps;
    private MapPoint.Fix fix;
    private final Runnable ageTick = this::refreshAge;
    private boolean gpsRequested, fixture;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!FOLDER.equals(getIntent().getStringExtra("folder"))) {
            toast(R.string.places_map_error);
            finish();
            return;
        }
        BackCompat.register(this, this::handleBack);
    }

    private static File readableMap(LibraryEngine engine, boolean allowFixture) {
        if (!engine.storageAvailable()) return null;
        File pack = engine.packDir();
        File folder = new File(pack, FOLDER);
        // openMap in debug builds also supports a small local viewer fixture.
        if (allowFixture) {
            if (!new File(folder, "index.html").isFile()) return null;
        } else if (new Readiness(engine.catalog, engine.torrentIndex(), Collections.singleton(FOLDER),
                engine.verified(), pack).map != Readiness.MapState.AVAILABLE) return null;
        return pack.equals(engine.packDir()) && engine.storageAvailable()
                && (allowFixture || engine.verified().contains(FOLDER)) ? folder : null;
    }

    private void createViewer() {
        saved = new SavedPlaces(getNoBackupFilesDir());
        kinds = NearbyPlaces.labels(getResources().getStringArray(R.array.places_kinds));
        gps = new MapGps(this, this::located, this::gpsMessage);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        ArkUi.edgeToEdge(root);
        LinearLayout toolbar = ui.row();
        toolbar.setPaddingRelative(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
        toolbar.addView(ui.iconButton("back", getString(R.string.to_library), v -> handleBack()));
        setTitle(R.string.india);
        TextView heading = ui.heading(getString(R.string.india), 16);
        heading.setPaddingRelative(ui.dp(4), 0, 0, 0);
        toolbar.addView(heading, weight());
        TextView savedButton = ui.button(getString(R.string.places_saved), false, v -> atCenter(this::showSaved));
        savedButton.setContentDescription(getString(R.string.places_saved_title));
        toolbar.addView(savedButton);
        toolbar.addView(ui.button(getString(R.string.places_gps), true, v -> atCenter(p -> explainGps())));
        root.addView(toolbar);
        root.addView(ui.divider());
        web = new WebView(this);
        root.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        gpsStatus = ui.text("", 13, ui.blue, true);
        gpsStatus.setGravity(Gravity.CENTER_VERTICAL);
        gpsStatus.setPadding(ui.dp(12), ui.dp(4), ui.dp(4), ui.dp(4));
        gpsRow = statusRow(gpsStatus, R.string.places_gps_clear, this::clearGps);
        root.addView(gpsRow);
        TextView hint = ui.text(getString(R.string.places_measure_hint), 13, ui.ink, false);
        hint.setPadding(ui.dp(12), 0, ui.dp(4), 0);
        measuring = statusRow(hint, R.string.places_measure_cancel, this::clearMeasurement);
        root.addView(measuring);
        root.addView(ui.divider());
        LinearLayout actions = ui.row();
        actions.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        actions.addView(ui.button(getString(R.string.places_save), false, v -> atCenter(this::save)), weight());
        actions.addView(ui.button(getString(R.string.places_nearby), false, v -> atCenter(this::nearby)), weight());
        measure = ui.button(getString(R.string.places_measure), false, v -> atCenter(this::measure));
        actions.addView(measure, weight());
        root.addView(actions);
        setContentView(root);
        loadViewer();
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    private LinearLayout statusRow(TextView label, int description, Runnable close) {
        LinearLayout row = ui.row();
        row.setBackgroundColor(ui.soft);
        row.addView(label, weight());
        row.addView(ui.iconButton("close", getString(description), v -> close.run()));
        row.setVisibility(View.GONE);
        return row;
    }

    @SuppressLint("SetJavaScriptEnabled") // The local MapLibre renderer needs JS; no JS interface or web geolocation.
    private void loadViewer() {
        web.setSaveEnabled(false);
        web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setGeolocationEnabled(false);
        ws.setDomStorageEnabled(false);
        ws.setCacheMode(WebSettings.LOAD_NO_CACHE);
        bindDirectory();
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage message) { return true; }
        });
        web.loadUrl("https://" + PackWebClient.HOST + "/index.html");
    }

    private void bindDirectory() {
        PackWebClient client = new PackWebClient(directory, viewerLabels());
        client.onHome = this::finish;
        client.onRendererGone = view -> rendererGone(view, R.string.places_map_error);
        web.setWebViewClient(client);
    }

    private String viewerLabels() {
        Map<String, Object> labels = new HashMap<>();
        labels.put("lang", getResources().getConfiguration().getLocales().get(0).getLanguage());
        labels.put("title", getString(R.string.india));
        labels.put("hint", getString(R.string.places_center_hint));
        labels.put("search", getString(R.string.places_search));
        labels.put("loading", getString(R.string.places_loading));
        labels.put("none", getString(R.string.places_none));
        labels.put("mapError", getString(R.string.places_map_error));
        labels.put("searchError", getString(R.string.places_search_error));
        labels.put("kinds", kinds);
        Map<String, String> locale = new HashMap<>();
        locale.put("Map.Title", getString(R.string.india));
        locale.put("Marker.Title", getString(R.string.places_pin));
        locale.put("NavigationControl.ZoomIn", getString(R.string.zoom_in));
        locale.put("NavigationControl.ZoomOut", getString(R.string.zoom_out));
        locale.put("NavigationControl.ResetBearing", getString(R.string.places_north));
        locale.put("AttributionControl.ToggleAttribution", getString(R.string.places_credits));
        locale.put("ScaleControl.Meters", getString(R.string.places_scale_m));
        locale.put("ScaleControl.Kilometers", getString(R.string.places_scale_km));
        labels.put("locale", locale);
        return new JSONObject(labels).toString();
    }

    private void atCenter(Consumer<MapPoint> action) {
        if (!reading()) return;
        web.evaluateJavascript("window.arkMap && window.arkMap.center()", value -> {
            if (!reading()) return;
            MapPoint point;
            try {
                JSONArray a = new JSONArray(value == null ? "" : value);
                point = new MapPoint(a.getDouble(0), a.getDouble(1), a.getDouble(2));
            } catch (JSONException | IllegalArgumentException malformed) {
                toast(R.string.places_not_ready);
                return;
            }
            action.accept(point);
        });
    }

    // Only validated numbers and a boolean cross into the viewer. No names, permissions or saved list.
    private void moveTo(MapPoint point, boolean gpsPin) {
        if (!reading()) return;
        web.evaluateJavascript("window.arkMap && window.arkMap.show(" + point.lat + "," + point.lon + ","
                + point.zoom + "," + gpsPin + ")", null);
    }

    private String coordinates(MapPoint point) {
        return getString(R.string.places_coordinates, point.lat, point.lon);
    }

    private String distance(double metres) {
        return metres < 1000 ? getString(R.string.places_metres, Math.round(metres))
                : getString(R.string.places_km, metres / 1000);
    }

    private void measure(MapPoint point) {
        if (start == null) {
            start = point;
            web.evaluateJavascript("window.arkMap.measure(" + point.lat + "," + point.lon + ")", null);
            measuring.setVisibility(View.VISIBLE);
            measure.setText(R.string.places_end);
            return;
        }
        show(new AlertDialog.Builder(this).setTitle(R.string.places_distance)
                .setMessage(getString(R.string.places_measurement, distance(start.metresTo(point)),
                        coordinates(start), coordinates(point)))
                .setNegativeButton(R.string.places_change_end, null)
                .setPositiveButton(R.string.clear, (d, which) -> clearMeasurement()));
    }

    private void clearMeasurement() {
        start = null;
        measure.setText(R.string.places_measure);
        measuring.setVisibility(View.GONE);
        if (web != null) web.evaluateJavascript("window.arkMap && window.arkMap.measure()", null);
    }

    private void explainGps() {
        if (gps.waiting()) { clearGps(); return; }
        show(new AlertDialog.Builder(this).setTitle(R.string.places_gps_title).setMessage(R.string.places_gps_reason)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.places_gps_use, (d, which) -> {
                    clearGps();
                    if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                        gps.request();
                    } else {
                        // Android 12+ requires both in the same request. Approximate-only cannot use satellite GPS.
                        requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,
                                Manifest.permission.ACCESS_FINE_LOCATION}, GPS_PERMISSION);
                    }
                }));
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != GPS_PERMISSION || gps == null) return;
        if (results.length == 0 || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            gpsMessage(R.string.places_gps_denied);
        } else if (reading()) gps.request();
        else gpsRequested = true; // permission result can arrive just before onResume
    }

    private void gpsMessage(int message) {
        gpsStatus.setText(message);
        gpsStatus.setAccessibilityDelegate(null);
        gpsStatus.setClickable(false);
        gpsStatus.setFocusable(false);
        gpsRow.setVisibility(View.VISIBLE);
    }

    private void located(MapPoint.Fix update) {
        fix = update;
        if (fix.point.inExtract()) {
            moveTo(fix.point, true);
            ui.clickable(gpsStatus, ui.soft, 8, v -> moveTo(update.point, true));
        }
        refreshAge();
    }

    private void refreshAge() {
        if (fix == null || !reading()) return;
        long seconds = fix.ageSeconds(SystemClock.elapsedRealtimeNanos());
        String when = seconds < 60 ? getString(R.string.places_gps_recent, seconds)
                : getString(R.string.places_gps_old, seconds / 60);
        String where = fix.point.inExtract() ? getString(R.string.places_gps_center)
                : getString(R.string.places_gps_outside, coordinates(fix.point));
        gpsStatus.setText(getString(R.string.places_gps_fix, when, (long) Math.ceil(fix.accuracy), where));
        gpsStatus.postDelayed(ageTick, seconds < 60 ? 1000 : 60_000);
    }

    private void clearGps() {
        gps.stop();
        gpsRequested = false;
        fix = null;
        gpsStatus.removeCallbacks(ageTick);
        gpsStatus.setOnClickListener(null);
        gpsRow.setVisibility(View.GONE);
        if (web != null) web.evaluateJavascript("window.arkMap && window.arkMap.clearGps()", null);
    }

    @Override protected void onResume() {
        super.onResume();
        if (isFinishing()) return;
        boolean allowFixture = BuildConfig.DEBUG && (directory == null || fixture);
        checking.start(request -> {
            try {
                LibraryEngine engine = LibraryEngine.get(this);
                boolean debug = allowFixture && !engine.verified().contains(FOLDER);
                File folder = readableMap(engine, debug);
                request.post(() -> showMap(folder, debug));
            } catch (RuntimeException | LinkageError e) {
                request.post(() -> showMap(null, false));
            }
        });
    }

    private void showMap(File folder, boolean debug) {
        if (isFinishing() || isDestroyed()) return;
        if (folder == null) {
            toast(R.string.places_map_error);
            finish();
            return;
        }
        fixture = debug;
        if (directory == null) {
            directory = folder;
            createViewer();
        } else if (!directory.equals(folder)) {
            // Keep the live map's centre and zoom; only future tile reads need the new root.
            directory = folder;
            bindDirectory();
        }
        resumeWeb();
        if (gpsRequested) {
            gpsRequested = false;
            gps.request();
        } else if (fix != null) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
                refreshAge();
            else clearGps();
        }
    }

    @Override protected void onPause() {
        checking.cancel();
        if (gps != null && gps.waiting()) clearGps();
        if (gpsStatus != null) gpsStatus.removeCallbacks(ageTick);
        super.onPause();
    }

    private AlertDialog show(AlertDialog.Builder builder) {
        if (dialog != null) dialog.dismiss();
        dialog = builder.show();
        return dialog;
    }

    private void toast(int message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void save(MapPoint point) {
        LinearLayout content = dialogContent();
        content.addView(ui.text(getString(R.string.places_private, coordinates(point)), 14, ui.muted, false));
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setMinHeight(ui.dp(48));
        name.setHint(R.string.places_name);
        name.setSaveEnabled(false);
        name.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        name.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(SavedPlaces.MAX_NAME)});
        ui.add(content, name, 8);
        AlertDialog editor = show(new AlertDialog.Builder(this).setTitle(R.string.places_save)
                .setView(content).setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.save, null));
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String label = name.getText().toString().trim();
            if (!SavedPlaces.validName(label)) { name.setError(getString(R.string.places_invalid)); return; }
            button.setEnabled(false);
            edit(() -> saved.save(label, point), result -> {
                if (result == SavedPlaces.Change.DUPLICATE) {
                    name.setError(getString(R.string.places_duplicate));
                    button.setEnabled(true);
                } else {
                    editor.dismiss();
                    toast(result == SavedPlaces.Change.SAVED ? R.string.places_added : R.string.places_full);
                }
            }, () -> button.setEnabled(true));
        });
    }

    private interface DiskOperation<T> { T run() throws IOException; }

    private void edit(DiskOperation<SavedPlaces.Change> change, Consumer<SavedPlaces.Change> applied, Runnable failed) {
        disk.execute(() -> {
            try {
                SavedPlaces.Change result = change.run();
                runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) applied.accept(result); });
            } catch (IOException e) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) { failed.run(); toast(R.string.places_storage_error); }
                });
            }
        });
    }

    private void showSaved(MapPoint from) {
        results(R.string.places_saved_title, R.string.places_storage_error, saved::all, (content, places) -> {
            content.addView(ui.text(getString(places.isEmpty() ? R.string.places_empty : R.string.places_saved_hint),
                    14, ui.muted, false));
            places.forEach((name, point) -> {
                LinearLayout row = ui.row();
                row.addView(placeRow(name, getString(R.string.places_result,
                        distance(from.metresTo(point)), coordinates(point)), point), weight());
                row.addView(ui.iconButton("close", getString(R.string.places_remove, name), v ->
                        confirmRemove(name, point)));
                ui.add(content, row, 8);
            });
        });
    }

    private void confirmRemove(String name, MapPoint point) {
        show(new AlertDialog.Builder(this).setTitle(getString(R.string.places_remove, name))
                .setMessage(coordinates(point)).setNegativeButton(R.string.keep, null)
                .setPositiveButton(R.string.remove, (d, w) -> edit(() -> saved.remove(name, point),
                        result -> toast(result == SavedPlaces.Change.REMOVED
                                ? R.string.places_removed : R.string.places_changed), () -> {})));
    }

    private void nearby(MapPoint from) {
        File places = new File(directory, "places.tsv");
        results(R.string.places_nearby, R.string.places_search_error, () -> {
            try (InputStreamReader source = new InputStreamReader(new FileInputStream(places),
                    StandardCharsets.UTF_8)) {
                return NearbyPlaces.find(source, from);
            }
        }, (content, groups) -> {
            content.addView(ui.text(getString(R.string.places_coverage, NearbyPlaces.LIMIT, NearbyPlaces.RADIUS_KM),
                    13, ui.muted, false));
            if (groups.isEmpty()) ui.add(content, ui.heading(getString(R.string.places_no_nearby), 15), 14);
            String[] titles = getResources().getStringArray(R.array.places_groups);
            for (Map.Entry<NearbyPlaces.Group, List<NearbyPlaces.Result>> group : groups.entrySet()) {
                ui.add(content, ui.heading(titles[group.getKey().ordinal()], 16), 18);
                for (NearbyPlaces.Result hit : group.getValue()) {
                    String kind = kinds.get(hit.kind);
                    String detail = getString(R.string.places_result, distance(hit.metres), kind);
                    if (!hit.state.isEmpty()) detail = getString(R.string.places_result, detail, hit.state);
                    ui.add(content, placeRow(hit.name, detail, hit.point), 6);
                }
            }
        });
    }

    private LinearLayout placeRow(String name, String detail, MapPoint point) {
        LinearLayout row = ui.simpleRow("map", name, detail);
        ui.clickable(row, ui.card, 10, v -> { dialog.dismiss(); moveTo(point, false); });
        ArkUi.group(row, getString(R.string.places_show, name, detail));
        return row;
    }

    private LinearLayout dialogContent() {
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(8));
        return content;
    }

    private <T> void results(int title, int error, DiskOperation<T> read, BiConsumer<LinearLayout, T> render) {
        LinearLayout content = dialogContent();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        TextView status = ui.text(getString(R.string.places_loading), 14, ui.muted, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status);
        AlertDialog list = show(new AlertDialog.Builder(this).setTitle(title).setView(scroll)
                .setNegativeButton(R.string.close, null));
        Future<?> task = disk.submit(() -> {
            try {
                T data = read.run();
                runOnUiThread(() -> {
                    if (!list.isShowing() || isDestroyed()) return;
                    content.removeAllViews();
                    render.accept(content, data);
                });
            } catch (IOException e) {
                runOnUiThread(() -> { if (list.isShowing()) status.setText(error); });
            }
        });
        list.setOnDismissListener(d -> task.cancel(true));
    }

    @Override protected void onDestroy() {
        checking.cancel();
        if (dialog != null) dialog.dismiss();
        if (gps != null) gps.stop();
        disk.shutdown(); // allow a confirmed private save to finish
        super.onDestroy();
    }

    /** Android 8-12 path; Android 13+ back gestures go through BackCompat (OnBackInvokedCallback). */
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() { handleBack(); }
    private void handleBack() { if (start != null) clearMeasurement(); else finish(); }
}
