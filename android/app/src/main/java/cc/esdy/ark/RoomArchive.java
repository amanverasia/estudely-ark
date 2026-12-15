package cc.esdy.ark;

import android.os.Process;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

import org.kiwix.libzim.Archive;
import org.kiwix.libzim.DirectAccessInfo;
import org.kiwix.libzim.Item;

/** JNI boundary for the reading room. No native object may outlive a call except the owned archive. */
interface RoomArchive {
    interface Opener { RoomArchive open(File file) throws Exception; }

    final class Resource {
        final String path, mime, type;
        final long size;
        final InputStream body;

        Resource(String path, String mime, long size, InputStream body) {
            this.path = path;
            this.mime = mime;
            this.type = mime.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
            this.size = size;
            this.body = body;
        }

        boolean html() { return "text/html".equals(type) || "application/xhtml+xml".equals(type); }
    }

    Resource read(String path, String query, boolean head) throws Exception;
    List<ZimSearch.Result> search(String text, BooleanSupplier cancelled);
    void close();

    final class Kiwix implements RoomArchive {
        private final Archive archive;
        private final File file;

        Kiwix(File file) throws Exception {
            this.file = file;
            archive = new Archive(file.getAbsolutePath());
            try {
                archive.setClusterCacheMaxSize(8L << 20);
                archive.setDirentCacheMaxSize(2048);
            } catch (RuntimeException | LinkageError e) {
                archive.dispose();
                throw e;
            }
        }

        @Override public Resource read(String path, String query, boolean head) throws Exception {
            Item item;
            if (path.isEmpty()) {
                item = archive.getMainEntry().getItem(true);
            } else {
                String entry = ZimWebClient.resolveEntry(path, query, query == null ? null : PackServer.decode(query),
                        archive::hasEntryByPath);
                if (entry == null) return null;
                item = archive.getEntryByPath(entry).getItem(true);
            }
            // Resolve the archive's own redirects internally. Relatives belong to the target, not the alias.
            String target = item.getPath(), mime = item.getMimetype();
            long size = item.getSize();
            if (size < 0) throw new IOException("Invalid item length");
            String lower = mime.toLowerCase(Locale.ROOT);
            boolean render = lower.startsWith("text/html") || lower.startsWith("application/xhtml+xml")
                    || lower.startsWith("text/css");
            InputStream body = null;
            if (render) {
                body = new ByteArrayInputStream(ZimEntryData.readBuffered(item, size));
            } else if (!head) {
                // Direct media (including PDFs) can be much larger than the Java heap. Open our own
                // bounded slice on the selected file so eviction never invalidates an in-flight response.
                DirectAccessInfo info = item.getDirectAccessInformation();
                if (info != null && info.filename != null && !info.filename.isEmpty()
                        && file.equals(new File(info.filename).getCanonicalFile())) {
                    body = ZimEntryData.openFileSlice(file.getPath(), info.offset, size, Process.is64Bit());
                }
                if (body == null) {
                    body = new ByteArrayInputStream(ZimEntryData.readBuffered(item, size, 8L << 20));
                }
            }
            return new Resource(target, mime, size, body);
        }

        @Override public List<ZimSearch.Result> search(String text, BooleanSupplier cancelled) {
            return ZimSearch.find(archive, text, 25, cancelled);
        }

        @Override public void close() { archive.dispose(); }
    }
}
