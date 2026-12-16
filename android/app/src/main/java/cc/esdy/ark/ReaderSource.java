package cc.esdy.ark;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.function.Function;

/** The catalogue ID survives moves. A native handle belongs to just one version of the file. */
final class ReaderSource {
    final String id;
    final File file;
    private final BasicFileAttributes version;

    private ReaderSource(String id, File file, BasicFileAttributes version) {
        this.id = id;
        this.file = file;
        this.version = version;
    }

    /** Only the first launch needs the absolute path. Never fall back to it for a missing book. */
    static ReaderSource resolve(File pack, String id, String path, boolean debug,
                                Function<String, File> readableBook) throws IOException {
        File original = path == null || path.isEmpty() ? null : new File(path);
        if (id == null && original != null) id = Bookmark.relative(pack, original);
        File file = id != null ? readableBook.apply(id) : debug ? original : null;
        if (file == null || (id != null && !file.equals(new File(pack, id)))) return null;
        BasicFileAttributes attrs = Files.readAttributes(file.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        return attrs.isRegularFile() && file.canRead() ? new ReaderSource(id, file, attrs) : null;
    }

    boolean sameFile(ReaderSource other) {
        return other != null && Objects.equals(id, other.id) && file.equals(other.file)
                && Objects.equals(version.fileKey(), other.version.fileKey())
                && version.size() == other.version.size()
                && version.lastModifiedTime().equals(other.version.lastModifiedTime());
    }

    /** Recheck after slow native work. Only an already accepted debug fixture can lack an ID. */
    boolean stillCurrent(File pack, Function<String, File> readableBook) throws IOException {
        return sameFile(resolve(pack, id, file.getPath(), id == null, readableBook));
    }
}
