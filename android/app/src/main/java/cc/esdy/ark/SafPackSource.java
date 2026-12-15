package cc.esdy.ark;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * A {@link PackImport.Source} over a folder picked with {@code ACTION_OPEN_DOCUMENT_TREE}.
 *
 * <p>Only read calls are made on the picked tree: {@code query}, {@code openInputStream} and metadata. Paths
 * from the manifest are resolved segment by segment against each folder's child list (one query per folder,
 * cached), never concatenated into a document URI, so a provider cannot be tricked into following {@code ..}.
 */
final class SafPackSource implements PackImport.Source {
    private static final String[] COLUMNS = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
    };

    private static final class Child {
        final Uri uri;
        final boolean directory;
        final long size;

        Child(Uri uri, boolean directory, long size) {
            this.uri = uri;
            this.directory = directory;
            this.size = size;
        }
    }

    private final ContentResolver resolver;
    private final Uri tree;
    private final Map<String, Map<String, Child>> folders = new HashMap<>();

    SafPackSource(Context context, Uri tree) {
        this.resolver = context.getContentResolver();
        this.tree = tree;
    }

    /**
     * The folder that holds MANIFEST.tsv: the picked one, or a direct child if the picked folder is a wrapper
     * (drives often show up as one folder). Several candidates are returned for the caller to choose from.
     */
    static List<Uri> packRoots(Context context, Uri picked) {
        List<Uri> out = new ArrayList<>();
        if (hasManifest(context, picked)) {
            out.add(picked);
            return out;
        }
        for (Map.Entry<String, Child> child : new SafPackSource(context, picked).childrenOf(picked).entrySet()) {
            if (child.getValue().directory && hasManifest(context, child.getValue().uri)) out.add(child.getValue().uri);
        }
        return out;
    }

    private static boolean hasManifest(Context context, Uri tree) {
        SafPackSource source = new SafPackSource(context, tree);
        try {
            return source.resolveChild("MANIFEST.tsv") != null;
        } catch (IOException e) {
            return false;
        }
    }

    /** A short, user-facing name for a picked tree or child pack root (its last display segment). */
    static String displayName(Context context, Uri uri) {
        try {
            String id;
            try {
                id = DocumentsContract.getDocumentId(uri);
            } catch (IllegalArgumentException root) {
                id = DocumentsContract.getTreeDocumentId(uri);
            }
            return lastPathSegment(id);
        } catch (RuntimeException e) {
            return String.valueOf(uri);
        }
    }

    static String lastPathSegment(String id) {
        if (id == null) return "";
        int colon = id.indexOf(':');
        String path = colon >= 0 ? id.substring(colon + 1) : id;
        while (path.endsWith("/") && path.length() > 1) path = path.substring(0, path.length() - 1);
        if (path.contains("/")) path = path.substring(path.lastIndexOf('/') + 1);
        return path.isEmpty() || "/".equals(path) ? id : path;
    }

    @Override public InputStream open(String rel) throws IOException {
        Uri uri = resolveFile(rel);
        if (uri == null) throw new IOException(rel + " is not on the drive");
        InputStream in = resolver.openInputStream(uri);
        if (in == null) throw new IOException("Could not read " + rel);
        return in;
    }

    @Override public long size(String rel) throws IOException {
        Child child = resolveChild(rel);
        if (child == null) throw new IOException(rel + " is not on the drive");
        return child.size;
    }

    @Override public boolean exists(String rel) {
        try {
            return resolveChild(rel) != null;
        } catch (IOException e) {
            return false;
        }
    }

    private Uri resolveFile(String rel) throws IOException {
        Child child = resolveChild(rel);
        return child == null || child.directory ? null : child.uri;
    }

    /** Walks the manifest path one segment at a time through cached folder listings. */
    private Child resolveChild(String rel) throws IOException {
        if (rel == null || rel.isEmpty()) return null;
        String[] segments = rel.split("/", -1);
        Uri folder = tree;
        for (int i = 0; i < segments.length; i++) {
            if (segments[i].isEmpty() || segments[i].equals(".") || segments[i].equals("..")) return null;
            Child child = childrenOf(folder).get(segments[i]);
            if (child == null) return null;
            if (i == segments.length - 1) return child;
            if (!child.directory) return null;
            folder = child.uri;
        }
        return null;
    }

    /** Lists one folder, once per tree document id. */
    private Map<String, Child> childrenOf(Uri folder) {
        String key;
        try {
            key = DocumentsContract.getDocumentId(folder);
        } catch (IllegalArgumentException root) {
            key = DocumentsContract.getTreeDocumentId(folder); // the picked tree root has no document id of its own
        }
        Map<String, Child> cached = folders.get(key);
        if (cached != null) return cached;
        Map<String, Child> children = new HashMap<>();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, key);
        try (Cursor c = resolver.query(childrenUri, COLUMNS, null, null, null)) {
            if (c != null) {
                int sizeColumn = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
                while (c.moveToNext()) {
                    String id = c.getString(0);
                    String name = c.getString(1);
                    String type = c.getString(2);
                    boolean directory = DocumentsContract.Document.MIME_TYPE_DIR.equals(type);
                    long size = sizeColumn < 0 || c.isNull(sizeColumn) ? -1 : c.getLong(sizeColumn);
                    if (id != null && name != null) {
                        children.put(name, new Child(
                                DocumentsContract.buildDocumentUriUsingTree(tree, id), directory, size));
                    }
                }
            }
        } catch (RuntimeException e) {
            android.util.Log.w("EstudelyArk", "import: could not list a folder", e);
        }
        folders.put(key, children);
        return children;
    }

    /** Direct child folder names, for the "which folder on this drive" chooser. */
    static LinkedHashSet<String> childFolderNames(Context context, Uri tree) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (Map.Entry<String, Child> child : new SafPackSource(context, tree).childrenOf(tree).entrySet())
            if (child.getValue().directory) names.add(child.getKey());
        return names;
    }

    /** Whether the provider is Android's own external-storage one (USB/SD) rather than a cloud provider. */
    static boolean isLocal(Uri tree) {
        return "com.android.externalstorage.documents".equals(tree.getAuthority());
    }
}
