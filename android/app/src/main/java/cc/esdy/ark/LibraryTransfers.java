package cc.esdy.ark;

import static cc.esdy.ark.ui.ArkUi.gb;

import cc.esdy.ark.ui.ArkUi;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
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
    private final SharedPreferences presentation;
    private final LibraryWork work;
    private final Handler ui;
    private LibrarySnapshot snapshot;
    private NsdDiscovery receiveDiscovery;
    private AlertDialog receiveDialog;

    LibraryTransfers(MainActivity activity, ArkUi style, LibraryEngine engine, SharedPreferences presentation,
                     LibraryWork work, Handler ui) {
        this.activity = activity;
        this.style = style;
        this.engine = engine;
        this.presentation = presentation;
        this.work = work;
        this.ui = ui;
    }

    private int dp(float value) { return style.dp(value); }

    boolean choosingSource() { return importTree != null || importHttpBase != null; }

    void libraryUpdated(LibrarySnapshot next) { snapshot = next; }

    void restore(Bundle state) {
        Uri restoredTree = state == null ? null : state.getParcelable(STATE_IMPORT_TREE);
        Uri restoredRoot = state == null ? null : state.getParcelable(STATE_IMPORT_ROOT);
        Uri orphanTree = ImportService.savedTree(activity);
        if (orphanTree != null && ImportTreeState.releaseOnStart(orphanTree.toString(),
                restoredTree == null ? null : restoredTree.toString(), ImportService.isRunning())) {
            ImportService.releaseOrphan(activity, orphanTree);
            restoredTree = null;
        }
        // A rotation or process restore mid-import: pick up where the picker flow was.
        if (restoredTree != null && orphanTree != null && restoredTree.equals(orphanTree)) {
            importTree = restoredTree;
            List<String> checked = state.getStringArrayList(STATE_CHECKED);
            if (checked != null) checkedImports.addAll(checked);
            if (restoredRoot != null) inspectPack(restoredRoot);
            else findPackRoots(restoredTree);
        }
    }

    void save(Bundle state) {
        if (importTree != null) {
            state.putParcelable(STATE_IMPORT_TREE, importTree);
            state.putStringArrayList(STATE_CHECKED, new ArrayList<>(checkedImports));
            if (importRoot != null) state.putParcelable(STATE_IMPORT_ROOT, importRoot);
        }
    }

    // ---- import from a drive ----

    private static final int REQUEST_IMPORT_TREE = 41;
    private static final String STATE_IMPORT_TREE = "importTree", STATE_IMPORT_ROOT = "importRoot";
    private static final String STATE_CHECKED = "checkedImports";
    private final Set<String> checkedImports = new HashSet<>();
    /** The picked drive folder; its grant is released if the import never starts. */
    private Uri importTree;
    /** The verified pack folder inside {@link #importTree} (may equal it or be a direct child). */
    private Uri importRoot;
    /** When copying from another phone: its session URL; null for a USB/SD import. */
    private String importHttpBase;

    void startImportPicker() {
        if (PackServerService.isRunning()) { activity.toast(activity.getString(R.string.stop_before_import)); return; }
        if (engine.isRechecking()) { activity.toast(activity.getString(R.string.check_wait)); return; }
        if (ImportService.isRunning()) { activity.toast(activity.getString(R.string.already_importing)); return; }
        if (!engine.importAllowed()) {
            activity.toast(snapshot.moving ? activity.getString(R.string.move_wait)
                    : !snapshot.storageAvailable ? activity.getString(R.string.storage_needed, snapshot.storageName)
                    : activity.getString(R.string.pause_first));
            return;
        }
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        activity.startActivityForResult(pick, REQUEST_IMPORT_TREE);
    }

    void onActivityResult(int request, int result, Intent data) {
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
            // Saved subjects stay in the list (disabled), so an empty list means no subject is whole on the source.
            String where = importHttpBase != null ? activity.getString(R.string.other_phone) : activity.getString(R.string.this_drive);
            releaseImportTree();
            importHttpBase = null;
            activity.showAlert(new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.nothing_import))
                    .setMessage(activity.getString(plans.isEmpty() ? R.string.source_empty : R.string.source_incomplete, where))
                    .setPositiveButton(activity.getString(R.string.ok), null).create());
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
                .setTitle(activity.getString(R.string.from_source, importHttpBase != null
                        ? importHttpBase.replaceFirst("^https?://([^/]+)/.*$", "$1")
                        : SafPackSource.displayName(activity, importRoot != null ? importRoot : importTree)))
                .setView(container)
                .setPositiveButton(activity.getString(R.string.import_action), null)
                .setNegativeButton(activity.getString(R.string.cancel), (d, w) -> {
                    releaseImportTree();
                    importHttpBase = null;
                })
                .setOnCancelListener(d -> {
                    releaseImportTree();
                    importHttpBase = null;
                })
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
        if (need + LibraryMover.MARGIN_BYTES > free) {
            activity.showAlert(new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.space_error))
                    .setMessage(activity.getString(R.string.import_space, gb(need), gb(free)))
                    .setPositiveButton(activity.getString(R.string.ok), null).create());
            return false;
        }
        if (importHttpBase != null) {
            activity.requestNotifications();
            ImportService.startHttp(activity, importHttpBase, new ArrayList<>(ids));
            importHttpBase = null;
            checkedImports.clear();
            activity.requestSnapshot();
            return true;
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

    private static final String SHARE_DRAFT = "shareDraft";

    /** Sender: choose subjects, start the local server, show its address and code. */
    void showShareSheet() {
        if (PackServerService.isRunning()) { showSharingStatus(); return; }
        if (activity.storageBusy()) { activity.toast(activity.getString(R.string.operation_wait)); return; }
        if (ImportService.isRunning()) { activity.toast(activity.getString(R.string.import_wait)); return; }
        if (!engine.importAllowed()) {
            activity.toast(snapshot.moving ? activity.getString(R.string.move_wait)
                    : !snapshot.storageAvailable ? activity.getString(R.string.storage_needed, snapshot.storageName)
                    : activity.getString(R.string.pause_first));
            return;
        }
        List<ModuleCatalog.Module> ready = snapshot.ready;
        if (ready.isEmpty()) { activity.toast(activity.getString(R.string.save_first)); return; }
        Set<String> draft = new HashSet<>(presentation.getStringSet(SHARE_DRAFT, new HashSet<>()));
        LinearLayout content = style.column();
        content.setPadding(dp(21), dp(6), dp(21), dp(6));
        List<CheckBox> boxes = new ArrayList<>();
        for (ModuleCatalog.Module m : ready) {
            CheckBox box = new CheckBox(activity);
            box.setText(m.title(activity));
            box.setTextSize(14);
            box.setTextColor(style.ink);
            box.setButtonTintList(ColorStateList.valueOf(style.blue));
            box.setMinHeight(dp(48));
            box.setChecked(draft.contains(m.id));
            content.addView(box);
            boxes.add(box);
        }
        ScrollView scroller = new ScrollView(activity);
        scroller.addView(content);
        showValidated(new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.share_phone))
                .setMessage(activity.getString(R.string.sharing_note))
                .setView(scroller), activity.getString(R.string.start_sharing), () -> {
            ArrayList<String> ids = new ArrayList<>();
            for (int i = 0; i < boxes.size(); i++) if (boxes.get(i).isChecked()) ids.add(ready.get(i).id);
            if (ids.isEmpty()) { activity.toast(activity.getString(R.string.select_subject)); return false; }
            if (activity.storageBusy()) { activity.toast(activity.getString(R.string.operation_wait)); return false; }
            presentation.edit().putStringSet(SHARE_DRAFT, new HashSet<>(ids)).apply();
            activity.requestNotifications();
            PackServerService.start(activity, ids, PackServer.newCode());
            ui.postDelayed(this::showSharingStatus, 800);
            return true;
        });
    }

    /** Sender: the live code and address, with Stop. */
    private void showSharingStatus() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.sharing_library))
                .setMessage("")
                .setPositiveButton(activity.getString(R.string.stop_sharing), (d, w) -> PackServerService.stop(activity))
                .setNegativeButton(activity.getString(R.string.close), null)
                .create();
        activity.showAlert(dialog);
        final int[] attempts = {0};
        Runnable update = new Runnable() {
            @Override public void run() {
                if (!dialog.isShowing()) return;
                if (!PackServerService.isRunning()) {
                    dialog.setMessage(activity.getString(R.string.sharing_stopped));
                    return;
                }
                work.job(() -> {
                    List<LocalAddress.Candidate> found = PackServerService.addresses(activity.getApplicationContext());
                    ui.post(() -> {
                        if (!dialog.isShowing() || activity.isDestroyed()) return;
                        if (!PackServerService.isRunning()) { run(); return; }
                        if (PackServerService.code().isEmpty()) dialog.setMessage(activity.getString(R.string.sharing_starting));
                        else showAddresses(found);
                        // Check again after the previous read, never queue overlapping interface scans.
                        ui.postDelayed(this, ++attempts[0] < 8 ? 500 : 3000);
                    });
                });
            }

            private void showAddresses(List<LocalAddress.Candidate> found) {
                StringBuilder where = new StringBuilder();
                if (found.isEmpty()) where.append(activity.getString(R.string.no_wifi));
                for (int i = 0; i < found.size(); i++) {
                    LocalAddress.Candidate address = found.get(i);
                    if (i > 0) where.append('\n');
                    where.append(activity.getString(i == 0 ? R.string.address : R.string.address_alt,
                            PackServerService.url(address).substring(7), activity.getString(address.kind.label)));
                }
                dialog.setMessage(activity.getString(R.string.pair_instructions, PackServerService.code(), where));
            }
        };
        update.run();
    }

    /** Receiver: find a sharing phone (or type its address), pair with its code, verify and plan. */
    void showReceiveSheet() {
        if (engine.isRechecking()) { activity.toast(activity.getString(R.string.check_wait)); return; }
        if (PackServerService.isRunning()) { activity.toast(activity.getString(R.string.stop_phone)); return; }
        if (ImportService.isRunning()) { activity.toast(activity.getString(R.string.import_wait)); return; }
        if (!snapshot.storageAvailable || snapshot.moving) { activity.toast(activity.getString(R.string.connect_storage)); return; }
        if (activity.isFinishing() || activity.isDestroyed()) return;
        stopReceiveDiscovery();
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

    /** Pairs, verifies the other phone's manifest with the built-in key, then shows the subject sheet. */
    private void connectAndInspect(String host, int port, String code) {
        activity.toast(activity.getString(R.string.connecting));
        work.job(() -> {
            String error = null, base = null;
            List<PackImport.SubjectPlan> plans = Collections.emptyList();
            try {
                String token = pair(host, port, code);
                base = "http://" + host + ":" + port + "/s/" + token + "/";
                HttpPackSource source = new HttpPackSource(base);
                PackImport.Manifest manifest = PackImport.readAndVerify(source, SshSig.releaseKey());
                PackImport.checkCompatible(manifest, engine.torrentIndex());
                source.loadList();
                plans = PackImport.plan(manifest, engine.catalog, engine.packDir(), source, engine.verified());
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String failure = error, url = base;
            final List<PackImport.SubjectPlan> planned = plans;
            activity.runOnUiThread(() -> {
                if (activity.isDestroyed()) return;
                if (failure != null) {
                    activity.showAlert(new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.copy_error))
                            .setMessage(failure)
                            .setPositiveButton(activity.getString(R.string.ok), null).create());
                    return;
                }
                importHttpBase = url;
                showImportSheet(planned);
            });
        });
    }

    /** Posts the pairing code and returns the session token. */
    private String pair(String host, int port, String code) throws java.io.IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("http://" + host + ":" + port + "/pair").openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(15_000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.getOutputStream().write(code.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        int status = c.getResponseCode();
        try (java.io.InputStream in = status == 200 ? c.getInputStream() : c.getErrorStream()) {
            String body = in == null ? "" : new String(BoundedInput.read(in,
                    "/pair response from the sharing phone", HttpPackSource.MAX_PAIR_BYTES),
                    java.nio.charset.StandardCharsets.UTF_8).trim();
            if (status != 200) {
                if (body.isEmpty() || body.equals(PackServer.WRONG_CODE)) body = activity.getString(R.string.wrong_code);
                else if (body.equals(PackServer.SHARING_STOPPED)) body = activity.getString(R.string.pairing_stopped);
                throw new java.io.IOException(body);
            }
            return body;
        } finally {
            c.disconnect();
        }
    }

    /** Shows the finished import's summary once, then refreshes the library. */
    void maybeShowImportResult() {
        PackImport.Summary s = ImportService.takeSummary();
        if (s == null || activity.isFinishing() || activity.isDestroyed()) return;
        String imported = activity.quantity(R.plurals.imported, s.imported);
        String message = s.cancelled ? activity.getString(R.string.cancelled_copy, imported)
                : imported + (s.alreadySaved > 0 ? " · " + activity.getString(R.string.already_saved, s.alreadySaved) : "")
                + (s.failed > 0 ? " · " + activity.getString(R.string.failed_subjects, s.failed) : "");
        activity.showAlert(new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.import_done)).setMessage(message)
                .setPositiveButton(activity.getString(R.string.ok), null).create());
        activity.requestSnapshot();
    }
}
