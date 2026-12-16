package cc.esdy.ark;

import org.kiwix.libzim.Archive;
import org.kiwix.libzim.ZimFileFormatException;

import java.io.File;

/** Load ZIM on first use. Android resolves libzim and libc++ through the wrapper's dependencies. */
final class ZimArchives {
    static { System.loadLibrary("zim_wrapper"); }

    private ZimArchives() {}

    static Archive open(File book) throws ZimFileFormatException {
        return new Archive(book.getAbsolutePath());
    }
}
