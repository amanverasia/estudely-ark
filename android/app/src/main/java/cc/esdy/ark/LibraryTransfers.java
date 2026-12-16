package cc.esdy.ark;

import static cc.esdy.ark.ui.ArkUi.gb;

import cc.esdy.ark.ui.ArkUi;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/** Activity-scoped drive import, local sharing and receive dialogs. */
final class LibraryTransfers {
    private final MainActivity activity;
    private final ArkUi style;
    private final LibraryEngine engine;
    private final SharingPrompts prompts;
    private final LibraryWork work;
    private final Handler ui;
    private LibrarySnapshot snapshot;
    private NsdDiscovery receiveDiscovery;
    private AlertDialog receiveDialog;

    LibraryTransfers(MainActivity activity, ArkUi style, LibraryEngine engine,
                     LibraryWork work, Handler ui) {
        this.activity = activity;
        this.style = style;
        this.engine = engine;
        this.prompts = new SharingPrompts(activity);
        this.work = work;
        this.ui = ui;
    }

    private int dp(float value) { return style.dp(value); }

    boolean choosingSource() { return importTree != null || nearby != null; }

    void libraryUpdated(LibrarySnapshot next) { snapshot = next; }

    void restore(Bundle state) {
        Uri restoredTree = state == null ? null : state.getParcelable(STATE_IMPORT_TREE);
        Uri restoredRoot = state == null ? null : state.getParcelable(STATE_IMPORT_ROOT);
        Uri orphanTree = ImportService.savedTree(activity);
        if (activity.isTaskRoot() && orphanTree != null && ImportTreeState.releaseOnStart(orphanTree.toString(),
                restoredTree == null ? null : restoredTree.toString(), ImportService.isRunning())) {
            ImportService.releaseOrphan(activity, orphanTree);
            restoredTree = null;
        }
        // A rotation or process restore mid-import: pick up where the picker flow was.
        if (restoredTree != null && orphanTree != null && restoredTree.equals(orphanTree)) {
            importTree = restoredTree;
            reusingTree = state.getBoolean(STATE_REUSING);
            if (reusingTree) return; // EditionActivity is using the grant; wait for its result.
            List<String> checked = state.getStringArrayList(STATE_CHECKED);
            if (checked != null) checkedImports.addAll(checked);
            if (restoredRoot != null) inspectPack(restoredRoot);
            else findPackRoots(restoredTree);
        }
    }

    void save(Bundle state) {
        if (importTree != null) {
            state.putParcelable(STATE_IMPORT_TREE, importTree);
            state.putBoolean(STATE_REUSING, reusingTree);
            state.putStringArrayList(STATE_CHECKED, new ArrayList<>(checkedImports));
            if (importRoot != null) state.putParcelable(STATE_IMPORT_ROOT, importRoot);
        }
    }

    // ---- import from a drive ----

    static final int REQUEST_IMPORT_TREE = 41;
    private static final int REQUEST_REUSE = 48;
    private static final String STATE_IMPORT_TREE = "importTree", STATE_IMPORT_ROOT = "importRoot";
    private static final String STATE_REUSING = "reusingTree";
    private static final String STATE_CHECKED = "checkedImports";
    private final Set<String> checkedImports = new HashSet<>();
    /** The picked drive folder; its grant is released if the import never starts. */
    private Uri importTree;
    /** The verified pack folder inside {@link #importTree} (may equal it or be a direct child). */
    private Uri importRoot;
    private boolean reusingTree;
    private static final int REQUEST_SCAN = 47;
    private NearbySession nearby;

    void onPermissionsResult(int request) { prompts.result(request); }

    void close() {
        stopReceiveDiscovery();
        leavePhone();
    }

    private void leavePhone() {
        if (nearby != null) nearby.close();
        nearby = null;
    }

    static String importBlocked(Activity activity) {
        LibraryEngine engine = LibraryEngine.get(activity);
        if (PackServerService.isRunning()) return activity.getString(R.string.stop_before_import);
        if (engine.isRechecking()) return activity.getString(R.string.check_wait);
        if (ImportService.isRunning()) return activity.getString(R.string.already_importing);
        if (engine.importAllowed()) return null;
        if (engine.moveCleanupDeferred()) return engine.recoveryMessage();
        if (engine.isMoving() || LibraryMoveService.isRunning()) return activity.getString(R.string.move_wait);
        if (!engine.storageAvailable()) return activity.getString(R.string.storage_needed, engine.storageName());
        return activity.getString(R.string.pause_first);
    }

    void startImportPicker() {
        String blocked = importBlocked(activity);
        if (blocked != null) {
            activity.toast(blocked);
            activity.cancelTool();
            return;
        }
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        activity.startActivityForResult(pick, REQUEST_IMPORT_TREE);
    }

    void onActivityResult(int request, int result, Intent data) {
        if (request == REQUEST_REUSE) {
            if (reusingTree) releaseImportTree();
            return;
        }
        if (request == REQUEST_SCAN) {
            if (result != Activity.RESULT_OK || data == null) return;
            ShareQr qr = ShareQr.parse(data.getStringExtra("qr"));
            if (qr == null) { activity.toast(activity.getString(R.string.nearby_bad_qr)); return; }
            if (qr.ssid == null) joinHotspot(qr);
            else prompts.hotspot(() -> joinHotspot(qr));
            return;
        }
        if (request != REQUEST_IMPORT_TREE || result != Activity.RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        releaseImportTree(); // a previous pick that never started; before the take, in case it is the same folder
        try {
            activity.getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // Some providers hand out a one-time grant only; reading still works while the process lives.
        }
        // Record the grant now, so it is released even if this activity is destroyed before the import starts.
        ImportService.saveTree(activity, tree);
        importTree = tree;
        importRoot = null;
        activity.dismissSheet();
        if (!SafPackSource.isLocal(tree)) activity.toast(activity.getString(R.string.cloud_folder));
        else activity.toast(activity.getString(R.string.finding_pack));
        findPackRoots(tree);
    }

    private void findPackRoots(Uri tree) {
        work.job(() -> {
            List<Uri> roots;
            try {
                roots = SafPackSource.packRoots(activity, tree);
            } catch (RuntimeException e) {
                android.util.Log.w("EstudelyArk", "import: could not inspect the drive", e);
                roots = Collections.emptyList();
            }
            List<Uri> found = roots;
            ui.post(() -> {
                if (activity.isDestroyed() || !tree.equals(importTree)) return;
                if (found.isEmpty()) {
                    releaseImportTree();
                    activity.showAlert(new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.pack_missing))
                            .setMessage(activity.getString(R.string.pick_pack))
                            .setPositiveButton(activity.getString(R.string.ok), null).create());
                } else if (found.size() == 1) {
                    inspectPack(found.get(0));
                } else {
                    String[] names = new String[found.size()];
                    for (int i = 0; i < names.length; i++) names[i] = SafPackSource.displayName(activity, found.get(i));
                    activity.showAlert(new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.which_folder))
                            .setItems(names, (d, which) -> inspectPack(found.get(which)))
                            .setNegativeButton(activity.getString(R.string.cancel), (d, w) -> releaseImportTree())
                            .setOnCancelListener(d -> releaseImportTree())
                            .create());
                }
            });
        });
    }

    /** Verifies the drive's manifest against the built-in key before listing subjects. */
    private void inspectPack(Uri root) {
        Uri picked = importTree;
        work.job(() -> {
            List<PackImport.SubjectPlan> plans = Collections.emptyList();
            String error = null;
            try {
                SafPackSource source = new SafPackSource(activity, root);
                PackImport.Manifest manifest = PackImport.readAndVerify(source, SshSig.releaseKey());
                PackImport.checkCompatible(manifest, engine.torrentIndex());
                plans = PackImport.plan(manifest, engine.catalog, engine.packDir(), source, engine.verified());
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            List<PackImport.SubjectPlan> p = plans;
            String failure = error;
            ui.post(() -> {
                if (activity.isDestroyed() || !picked.equals(importTree)) return;
                if (failure != null) {
                    releaseImportTree();
                    activity.showAlert(new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.invalid_pack))
                            .setMessage(activity.getString(R.string.invalid_detail)
                                    + "\n\n" + failure)
                            .setPositiveButton(activity.getString(R.string.ok), null).create());
                    return;
                }
                importRoot = root;
                showImportSheet(p);
            });
        });
    }

    private String importStatus(PackImport.Status status) {
        switch (status) {
            case NEW: return activity.getString(R.string.status_new);
            case PARTIAL: return activity.getString(R.string.status_partial);
            case PRESENT: return activity.getString(R.string.status_present);
            case ALREADY_SAVED: return activity.getString(R.string.status_saved);
            default: return activity.getString(R.string.status_missing);
        }
    }

    private void showImportSheet(List<PackImport.SubjectPlan> plans) {
        LinearLayout list = style.column();
        List<CheckBox> boxes = new ArrayList<>();
        List<PackImport.SubjectPlan> usable = new ArrayList<>();
        for (PackImport.SubjectPlan plan : plans) {
            if (plan.status == PackImport.Status.MISSING_ON_SOURCE) continue;
            CheckBox box = new CheckBox(activity);
            box.setText(activity.getString(R.string.details_three, plan.module.title(activity), gb(plan.sourceBytes), importStatus(plan.status)));
            box.setTextSize(14);
            box.setTextColor(style.ink);
            box.setButtonTintList(ColorStateList.valueOf(style.blue));
            box.setMinHeight(dp(48));
            box.setPaddingRelative(dp(11), dp(3), dp(9), dp(3));
            box.setEnabled(plan.status != PackImport.Status.ALREADY_SAVED);
            box.setChecked(box.isEnabled() && checkedImports.contains(plan.module.id));
            list.addView(box);
            boxes.add(box);
            usable.add(plan);
        }
        if (usable.isEmpty()) {
            // A valid partial pack may still have complete books. Reuse only local tree grants.
            boolean local = SafPackSource.isLocal(importRoot);
            activity.showAlert(new AlertDialog.Builder(activity).setTitle(R.string.drive_no_whole_subjects)
                    .setMessage(local ? R.string.drive_find_books : R.string.drive_find_local_books)
                    .setPositiveButton(R.string.edition_title, (d, w) -> {
                        Intent reuse = new Intent(activity, EditionActivity.class);
                        if (local) {
                            // Compare the actual pack (possibly a child), but keep the original grant
                            // until the edition screen returns, including across activity recreation.
                            reusingTree = true;
                            activity.startActivityForResult(reuse.setData(importRoot), REQUEST_REUSE);
                        } else {
                            releaseImportTree();
                            activity.startActivity(reuse);
                        }
                    })
                    .setNegativeButton(R.string.cancel, (d, w) -> releaseImportTree())
                    .setOnCancelListener(d -> releaseImportTree()).create());
            return;
        }
        TextView all = style.button(activity.getString(R.string.select_new), false, v -> {
            for (int i = 0; i < boxes.size(); i++) if (usable.get(i).status == PackImport.Status.NEW) boxes.get(i).setChecked(true);
        });
        LinearLayout listBox = style.column();
        listBox.setPadding(dp(8), 0, dp(8), 0);
        listBox.addView(all);
        listBox.addView(list);
        ScrollView scroller = new ScrollView(activity);
        scroller.addView(listBox);
        TextView footer = style.text("", 12, style.muted, false);
        footer.setPadding(dp(19), dp(4), dp(19), 0);
        LinearLayout container = style.column();
        container.addView(footer);
        container.addView(scroller, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        Runnable update = () -> {
            checkedImports.clear();
            long missing = 0;
            int count = 0;
            for (int i = 0; i < boxes.size(); i++) if (boxes.get(i).isChecked()) {
                checkedImports.add(usable.get(i).module.id);
                count++;
                missing += usable.get(i).missingBytes;
            }
            String subjects = activity.quantity(R.plurals.subject_count, count);
            String size = activity.getString(R.string.copy_size, gb(missing));
            footer.setText(snapshot == null ? activity.getString(R.string.details, subjects, size)
                    : activity.getString(R.string.details_three, subjects, size, activity.getString(R.string.free_size, gb(snapshot.free))));
        };
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.from_source,
                        SafPackSource.displayName(activity, importRoot != null ? importRoot : importTree)))
                .setView(container)
                .setPositiveButton(activity.getString(R.string.import_action), null)
                .setNegativeButton(activity.getString(R.string.cancel), (d, w) -> releaseImportTree())
                .setOnCancelListener(d -> releaseImportTree())
                .create();
        dialog.setOnShowListener(d -> {
            update.run();
            for (CheckBox b : boxes) b.setOnCheckedChangeListener((v, checked) -> update.run());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                List<String> ids = new ArrayList<>();
                long missing = 0;
                for (int i = 0; i < boxes.size(); i++) if (boxes.get(i).isChecked()) {
                    ids.add(usable.get(i).module.id);
                    missing += usable.get(i).missingBytes;
                }
                if (ids.isEmpty()) { activity.toast(activity.getString(R.string.select_subject)); return; }
                if (engine.isRechecking()) { activity.toast(activity.getString(R.string.check_wait)); return; }
                v.setEnabled(false);
                long need = missing;
                work.job(() -> {
                    long free = engine.allocatableBytes();
                    boolean allowed = engine.importAllowed();
                    ui.post(() -> {
                        if (activity.isDestroyed() || !dialog.isShowing()) return;
                        v.setEnabled(true);
                        if (!activity.isActive() || activity.isFinishing()) return;
                        if (!allowed) { activity.toast(activity.getString(R.string.wait_others)); return; }
                        if (startImport(ids, need, free)) dialog.dismiss();
                    });
                });
            });
        });
        activity.showAlert(dialog);
    }

    private boolean startImport(List<String> ids, long need, long free) {
        long required = need + LibraryMover.MARGIN_BYTES;
        if (required > free) {
            activity.showAlert(new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.space_error))
                    .setMessage(activity.getString(R.string.import_space, gb(required), gb(free)))
                    .setPositiveButton(activity.getString(R.string.ok), null).create());
            return false;
        }
        if (importTree == null) return false;
        activity.requestNotifications();
        Uri root = importRoot != null ? importRoot : importTree;
        ImportService.saveTree(activity, importTree);
        ImportService.start(activity, importTree, root, new ArrayList<>(ids));
        importTree = null; // the service releases the grant when it ends
        importRoot = null;
        checkedImports.clear();
        activity.requestSnapshot();
        return true;
    }

    void releaseImportTree() {
        checkedImports.clear();
        reusingTree = false;
        importRoot = null;
        if (importTree == null) return;
        ImportService.releaseOrphan(activity, importTree);
        importTree = null;
    }

    // The default positive button always dismisses the dialog, even when the input is invalid.
    private void showValidated(AlertDialog.Builder builder, String action, java.util.function.BooleanSupplier submit) {
        AlertDialog dialog = activity.showAlert(builder.setPositiveButton(action, null).setNegativeButton(activity.getString(R.string.cancel), null).create());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (submit.getAsBoolean()) dialog.dismiss();
        });
    }

    // ---- share with another phone ----

    void showNearby() {
        if (PackServerService.isRunning()) { showSharingStatus(); return; }
        activity.showAlert(new AlertDialog.Builder(activity).setTitle(R.string.nearby_library)
                .setItems(new String[]{activity.getString(R.string.share_phone), activity.getString(R.string.copy_phone)},
                        (d, which) -> {
                            activity.toolChosen();
                            if (which == 0) showShareSheet(); else showReceiveSheet();
                        })
                .setNegativeButton(R.string.cancel, (d, w) -> activity.cancelTool())
                .setOnCancelListener(d -> activity.cancelTool()).create());
    }

    /** No remembered selections: each session starts with an empty offer. */
    void showShareSheet() {
        if (PackServerService.isRunning()) { showSharingStatus(); return; }
        if (snapshot == null) return;
        if (activity.storageBusy()) { activity.toast(activity.getString(R.string.operation_wait)); return; }
        if (ImportService.isRunning()) { activity.toast(activity.getString(R.string.import_wait)); return; }
        if (!engine.importAllowed()) {
            activity.toast(engine.moveCleanupDeferred() ? engine.recoveryMessage() : snapshot.moving ? activity.getString(R.string.move_wait)
                    : !snapshot.storageAvailable ? activity.getString(R.string.storage_needed, snapshot.storageName)
                    : activity.getString(R.string.pause_first));
            return;
        }
        List<ModuleCatalog.Module> ready = NearbyOffer.choices(engine.catalog, engine.verified());
        if (ready.isEmpty()) {
            if (PackServerService.canOfferApk(activity)) shareOptions(new ArrayList<>(), 0);
            else activity.toast(activity.getString(R.string.save_first));
            return;
        }
        new NearbyPicker(activity, style, ready, null).show((picker, ids, bytes) -> {
            picker.dismiss();
            shareOptions(ids, bytes);
        }, () -> {}, null);
    }

    private void shareOptions(ArrayList<String> ids, long bytes) {
        LinearLayout content = style.column();
        content.setPadding(dp(21), dp(6), dp(21), dp(6));
        if (!ids.isEmpty()) {
            content.addView(style.text(activity.getString(R.string.catalog_total, ids.size(), gb(bytes)), 14, style.ink, true));
            style.add(content, style.text(names(ids), 13, style.muted, false), 6);
        }
        CheckBox hotspot = option(R.string.nearby_hotspot), apk = option(R.string.nearby_share_apk);
        style.add(content, hotspot, 12);
        style.add(content, style.text(activity.getString(R.string.nearby_hotspot_detail), 12, style.muted, false), 3);
        if (PackServerService.canOfferApk(activity)) {
            apk.setChecked(ids.isEmpty());
            apk.setEnabled(!ids.isEmpty());
            style.add(content, apk, 8);
            style.add(content, style.text(activity.getString(R.string.nearby_apk_detail), 12, style.muted, false), 3);
        } else style.add(content, style.text(activity.getString(R.string.nearby_split), 12, style.muted, false), 10);
        int[] minutes = {5, 10, 30};
        Spinner idle = new Spinner(activity);
        String[] intervals = new String[minutes.length];
        for (int i = 0; i < minutes.length; i++) intervals[i] = activity.getString(R.string.nearby_idle, minutes[i]);
        idle.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, intervals));
        idle.setSelection(1);
        idle.setMinimumHeight(dp(48));
        style.add(content, idle, 10);
        ScrollView scroller = new ScrollView(activity);
        scroller.addView(content);
        showValidated(new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.share_phone))
                .setView(scroller), activity.getString(R.string.start_sharing), () -> {
            if (activity.storageBusy()) { activity.toast(activity.getString(R.string.operation_wait)); return false; }
            boolean create = hotspot.isChecked(), offer = apk.isChecked();
            int timeout = minutes[idle.getSelectedItemPosition()];
            Runnable start = () -> prompts.notifications(() -> {
                PackServerService.start(activity, ids, PackServer.newCode(), create, offer, timeout);
                activity.dismissSheet();
                ui.postDelayed(() -> { showSharingStatus(); activity.requestSnapshot(); }, 300);
            });
            if (create) prompts.hotspot(start); else start.run();
            return true;
        });
    }

    private CheckBox option(int label) {
        CheckBox box = new CheckBox(activity);
        box.setText(label);
        box.setTextSize(14);
        box.setTextColor(style.ink);
        box.setButtonTintList(ColorStateList.valueOf(style.blue));
        box.setMinHeight(dp(48));
        return box;
    }

    private String names(List<String> ids) {
        List<String> names = new ArrayList<>();
        for (String id : ids) names.add(engine.catalog.find(id).title(activity));
        return String.join("\n", names);
    }

    private void showSharingStatus() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        new SharingStatus(activity, style, work, ui);
    }

    /** Receiver: find a sharing phone (or type its address), pair with its code, verify and plan. */
    void showReceiveSheet() {
        if (engine.isRechecking()) { activity.toast(activity.getString(R.string.check_wait)); return; }
        if (PackServerService.isRunning()) { activity.toast(activity.getString(R.string.stop_phone)); return; }
        if (ImportService.isRunning()) { activity.toast(activity.getString(R.string.import_wait)); return; }
        if (!snapshot.storageAvailable || snapshot.moving) { activity.toast(activity.getString(R.string.connect_storage)); return; }
        if (activity.isFinishing() || activity.isDestroyed()) return;
        stopReceiveDiscovery();
        leavePhone();
        activity.showAlert(new AlertDialog.Builder(activity).setTitle(R.string.copy_phone)
                .setItems(new String[]{activity.getString(R.string.nearby_scan), activity.getString(R.string.nearby_find),
                        activity.getString(R.string.enter_address)}, (d, which) -> {
                    if (which == 0) activity.startActivityForResult(new Intent(activity, QrScanActivity.class), REQUEST_SCAN);
                    else if (which == 1) discover();
                    else askAddress();
                }).setNegativeButton(R.string.cancel, null).create());
    }

    private void discover() {
        activity.toast(activity.getString(R.string.nearby_searching));
        NsdDiscovery nsd = new NsdDiscovery(activity.getApplicationContext());
        receiveDiscovery = nsd;
        AtomicReference<List<NsdDiscovery.Service>> found = new AtomicReference<>(Collections.emptyList());
        nsd.discover(found::set);
        ui.postAtTime(() -> {
            nsd.stopDiscovery();
            if (!canShowReceiveResult(nsd)) return;
            List<NsdDiscovery.Service> services = found.get();
            if (services.isEmpty()) {
                receiveDialog = new AlertDialog.Builder(activity)
                        .setTitle(activity.getString(R.string.copy_phone))
                        .setMessage(activity.getString(R.string.no_phone))
                        .setPositiveButton(activity.getString(R.string.enter_address), (d, w) -> {
                            if (canShowReceiveResult(nsd)) askAddress();
                        })
                        .setNegativeButton(activity.getString(R.string.cancel), null)
                        .show();
                return;
            }
            List<String> items = new ArrayList<>();
            for (NsdDiscovery.Service service : services) items.add(service.name);
            items.add(activity.getString(R.string.manual_address));
            receiveDialog = new AlertDialog.Builder(activity)
                    .setTitle(activity.getString(R.string.copy_phone))
                    .setItems(items.toArray(new String[0]), (d, which) -> {
                        if (!canShowReceiveResult(nsd)) return;
                        if (which == services.size()) { askAddress(); return; }
                        resolveSharingPhone(nsd, items.get(which), ui, new WeakReference<>(this));
                    })
                    .setNegativeButton(activity.getString(R.string.cancel), null)
                    .show();
        }, nsd, SystemClock.uptimeMillis() + 3500);
    }

    private boolean canShowReceiveResult(NsdDiscovery nsd) {
        return receiveDiscovery == nsd && !activity.isFinishing() && !activity.isDestroyed();
    }

    private static void resolveSharingPhone(NsdDiscovery nsd, String name, Handler ui,
                                            WeakReference<LibraryTransfers> owner) {
        nsd.resolve(name, (host, port) -> ui.post(() -> {
            LibraryTransfers flow = owner.get();
            if (flow == null || !flow.canShowReceiveResult(nsd)) return;
            if (host == null || port < 0) { flow.activity.toast(flow.activity.getString(R.string.unreachable)); return; }
            flow.askCode(host, port);
        }));
    }

    void stopReceiveDiscovery() {
        NsdDiscovery nsd = receiveDiscovery;
        receiveDiscovery = null;
        if (nsd != null) {
            ui.removeCallbacksAndMessages(nsd);
            nsd.stopDiscovery();
        }
        if (receiveDialog != null) {
            receiveDialog.dismiss();
            receiveDialog = null;
        }
    }

    private void askAddress() {
        android.widget.EditText input = new android.widget.EditText(activity);
        input.setHint("192.168.1.5:8080");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        showValidated(new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.phone_address))
                .setMessage(activity.getString(R.string.address_hint))
                .setView(input), activity.getString(R.string.next), () -> {
            SharingAddress address = SharingAddress.parse(input.getText().toString());
            if (address == null) {
                input.setError(activity.getString(R.string.address_error));
                input.requestFocus();
                return false;
            }
            askCode(address.host, address.port);
            return true;
        });
    }

    private void askCode(String host, int port) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        android.widget.EditText input = new android.widget.EditText(activity);
        input.setHint(activity.getString(R.string.code_hint));
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        showValidated(new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.code_from, host))
                .setMessage(activity.getString(R.string.code_detail))
                .setView(input), activity.getString(R.string.connect), () -> {
            String code = input.getText().toString().trim().toUpperCase(Locale.ROOT);
            if (!code.matches("[A-Z0-9]{6}")) {
                input.setError(activity.getString(R.string.code_error));
                input.requestFocus();
                return false;
            }
            connectAndInspect(host, port, code);
            return true;
        });
    }

    private void joinHotspot(ShareQr qr) {
        leavePhone();
        NearbySession session = new NearbySession();
        nearby = session;
        WeakReference<LibraryTransfers> owner = new WeakReference<>(this);
        session.join = ShareJoin.start(activity.getApplicationContext(), qr, new JoinResult(owner, session, qr));
    }

    /** The service can outlive the Activity that joined the network. */
    private static final class JoinResult implements ShareJoin.Callback {
        private final WeakReference<LibraryTransfers> owner;
        private final NearbySession session;
        private final ShareQr qr;

        JoinResult(WeakReference<LibraryTransfers> owner, NearbySession session, ShareQr qr) {
            this.owner = owner;
            this.session = session;
            this.qr = qr;
        }

        @Override public void connected(android.net.Network network) {
            LibraryTransfers flow = owner.get();
            if (flow == null || flow.nearby != session || network == null) return;
            session.network = network;
            flow.connectAndInspect(qr.host, qr.port, qr.code);
        }

        @Override public void failed(String reason) {
            LibraryTransfers flow = owner.get();
            if (flow == null || flow.nearby != session) return;
            flow.leavePhone();
            flow.activity.toast(reason);
        }
    }

    /** Pair and verify the edition before comparing. No local inventory goes to the sender. */
    private void connectAndInspect(String host, int port, String code) {
        if (nearby == null) nearby = new NearbySession();
        NearbySession session = nearby;
        activity.toast(activity.getString(R.string.connecting));
        work.job(() -> {
            try {
                String address = session.address(activity, host);
                String token = pair(session, address, port, code);
                session.base = "http://" + address + ":" + port + "/s/" + token + "/";
                HttpPackSource source = session.source();
                PackImport.Manifest manifest = PackImport.readAndVerify(source, SshSig.releaseKey());
                source.loadList();
                PackImport.Manifest target = PackImport.readAndVerify(
                        name -> activity.getAssets().open(name), SshSig.releaseKey());
                if (!NearbyOffer.sameEdition(manifest, target.bytes)) {
                    List<PackImport.Entry> changes = NearbyOffer.differences(manifest, target, source);
                    ui.post(() -> { if (nearby == session) showDifferentEdition(changes); });
                    return;
                }
                PackImport.checkCompatible(manifest, engine.torrentIndex());
                List<PackImport.SubjectPlan> plans = PackImport.plan(manifest, engine.catalog,
                        engine.packDir(), source, engine.verified());
                ui.post(() -> {
                    if (nearby != session || activity.isDestroyed() || activity.isFinishing()) return;
                    if (plans.isEmpty()) { phoneError(activity.getString(R.string.nearby_unavailable)); return; }
                    new NearbyPicker(activity, style, Collections.emptyList(), plans)
                            .show(this::confirmPhone, this::leavePhone, this::reverse);
                });
            } catch (Exception e) {
                String message = e instanceof PairProblem ? e.getMessage() : activity.getString(R.string.nearby_unavailable);
                ui.post(() -> { if (nearby == session) phoneError(message); });
            }
        });
    }

    private void showDifferentEdition(List<PackImport.Entry> changes) {
        StringBuilder detail = new StringBuilder(activity.getString(R.string.nearby_edition));
        for (PackImport.Entry file : changes)
            detail.append("\n\n").append(BookCatalog.title(file.path)).append(" · ").append(gb(file.bytes));
        phoneError(detail.toString());
    }

    private void phoneError(String message) {
        leavePhone();
        if (activity.isDestroyed() || activity.isFinishing()) return;
        activity.showAlert(new AlertDialog.Builder(activity).setTitle(R.string.copy_error).setMessage(message)
                .setPositiveButton(R.string.ok, null).create());
    }

    private void confirmPhone(AlertDialog picker, ArrayList<String> ids, long need) {
        NearbySession session = nearby;
        if (session == null) { picker.dismiss(); phoneError(activity.getString(R.string.nearby_unavailable)); return; }
        // Use the latest inventory for the preview. The service checks again against the live
        // library and free space. Hand off on the tap, before the user can switch apps.
        long required = need + LibraryMover.MARGIN_BYTES;
        if (required > snapshot.free) {
            activity.showAlert(new AlertDialog.Builder(activity).setTitle(R.string.space_error)
                    .setMessage(activity.getString(R.string.import_space, gb(required), gb(snapshot.free)))
                    .setPositiveButton(R.string.ok, null).create());
            return;
        }
        activity.showAlert(new AlertDialog.Builder(activity).setTitle(R.string.nearby_review)
                .setMessage(activity.getString(R.string.nearby_review_detail, gb(need), need) + "\n\n" + names(ids))
                .setNegativeButton(R.string.back, null)
                .setPositiveButton(R.string.nearby_copy, (d, w) -> prompts.notifications(() -> {
                    if (nearby != session || !picker.isShowing()) return;
                    if (!ImportService.startNearby(activity, session, ids)) {
                        activity.toast(activity.getString(R.string.wait_others)); return;
                    }
                    nearby = null; // The import now owns the network and releases it, even on failure.
                    picker.dismiss();
                    activity.dismissSheet();
                    ui.postDelayed(activity::requestSnapshot, 300);
                })).create());
    }

    /** Reverse direction is a fresh, separately approved offer. Never expose our catalogue on pairing. */
    private void reverse() {
        activity.showAlert(new AlertDialog.Builder(activity).setTitle(R.string.nearby_reverse)
                .setMessage(R.string.nearby_reverse_help)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.next, (d, w) -> showShareSheet()).create());
    }

    private static final class PairProblem extends java.io.IOException {
        PairProblem(String message) { super(message); }
    }

    /** Posts the pairing code and returns the session token. */
    private String pair(NearbySession session, String host, int port, String code) throws java.io.IOException {
        java.net.HttpURLConnection c = session.open(new java.net.URL("http://" + host + ":" + port + "/pair"));
        c.setConnectTimeout(10_000);
        c.setReadTimeout(15_000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        try {
            try (java.io.OutputStream out = c.getOutputStream()) {
                out.write(code.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            int status = c.getResponseCode();
            try (java.io.InputStream in = status == 200 ? c.getInputStream() : c.getErrorStream()) {
                String body = in == null ? "" : new String(BoundedInput.read(in,
                        "/pair response from the sharing phone", HttpPackSource.MAX_PAIR_BYTES),
                        java.nio.charset.StandardCharsets.UTF_8).trim();
                if (status != 200) throw new PairProblem(activity.getString(body.equals(PackServer.SHARING_STOPPED)
                        ? R.string.pairing_stopped : R.string.wrong_code));
                if (!body.matches("[a-f0-9]{32}")) throw new PairProblem(activity.getString(R.string.nearby_unavailable));
                return body;
            }
        } finally {
            c.disconnect();
        }
    }

    void cancelImport() {
        if (!ImportService.fromPhone()) { ImportService.cancel(activity); return; }
        activity.showAlert(new AlertDialog.Builder(activity).setTitle(R.string.cancel_import)
                .setMessage(R.string.nearby_cancel_detail)
                .setNegativeButton(R.string.back, null)
                .setPositiveButton(R.string.cancel_import, (d, w) -> ImportService.cancel(activity)).create());
    }

    /** Shows the finished import's summary once, then refreshes the library. */
    void maybeShowImportResult() {
        PackImport.Summary s = ImportService.takeSummary();
        if (s == null || activity.isFinishing() || activity.isDestroyed()) return;
        String imported = activity.quantity(R.plurals.imported, s.imported);
        String message = s.cancelled ? activity.getString(R.string.cancelled_copy, imported)
                : imported + (s.alreadySaved > 0 ? " · " + activity.getString(R.string.already_saved, s.alreadySaved) : "")
                + (s.failed > 0 ? " · " + activity.getString(R.string.failed_subjects, s.failed) : "");
        AlertDialog.Builder dialog = new AlertDialog.Builder(activity).setTitle(R.string.import_done)
                .setPositiveButton(R.string.ok, null);
        if (ImportService.fromPhone()) {
            if (s.cancelled) message = activity.getString(R.string.nearby_cancelled, imported);
            if (s.lowStorage) message += "\n\n" + activity.getString(R.string.space_error);
            if (s.failed > 0 || s.cancelled) message += "\n\n" + activity.getString(R.string.nearby_retry);
            dialog.setNeutralButton(R.string.nearby_reverse, (d, w) -> reverse());
        } else if (s.lowStorage) {
            message += "\n\n" + activity.getString(R.string.drive_repair_space, gb(LibraryMover.MARGIN_BYTES));
        } else if (s.repeatedMismatch) {
            message += "\n\n" + activity.getString(R.string.drive_mismatches);
        }
        activity.showAlert(dialog.setMessage(message).create());
        activity.requestSnapshot();
    }
}
