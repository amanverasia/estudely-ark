package cc.esdy.ark;

import android.content.Context;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.cos.COSDictionary;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import com.tom_roush.pdfbox.text.PDFTextStripper;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** On-demand structural reads. Normal scrolling, zoom and rendering never load PDFBox. */
final class PdfReading {
    private PdfReading() {}

    static PDDocument open(Context context, File file) throws IOException {
        PDFBoxResourceLoader.init(context.getApplicationContext());
        return PDDocument.load(file, MemoryUsageSetting.setupMixed(4L << 20, 128L << 20)
                .setTempDir(context.getCacheDir()));
    }

    static String text(PDDocument document, int page) throws IOException {
        if (!document.getCurrentAccessPermission().canExtractContent()) return "";
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setStartPage(page + 1);
        stripper.setEndPage(page + 1);
        return stripper.getText(document).trim();
    }

    static final class Chapter {
        final String title;
        final int page, depth;

        Chapter(String title, int page, int depth) {
            this.title = title;
            this.page = page;
            this.depth = depth;
        }
    }

    static List<Chapter> outline(PDDocument document) throws InterruptedException {
        PDDocumentOutline outline = document.getDocumentCatalog().getDocumentOutline();
        if (outline == null) return Collections.emptyList();
        // A destination references a PDF page dictionary, not its printed page number.
        Map<COSDictionary, Integer> pages = new IdentityHashMap<>();
        int index = 0;
        for (PDPage page : document.getPages()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            pages.put(page.getCOSObject(), index++);
        }
        List<Chapter> chapters = new ArrayList<>();
        visit(document, outline.getFirstChild(), pages, Collections.newSetFromMap(new IdentityHashMap<>()),
                chapters, 0);
        return chapters;
    }

    private static void visit(PDDocument document, PDOutlineItem item, Map<COSDictionary, Integer> pages,
                              Set<COSDictionary> seen, List<Chapter> chapters, int depth) throws InterruptedException {
        // Corrupt outlines can contain cycles. Follow internal page destinations only.
        while (item != null && seen.size() < 4096 && seen.add(item.getCOSObject())) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            try {
                PDPage destination = item.findDestinationPage(document);
                Integer page = destination == null ? null : pages.get(destination.getCOSObject());
                String title = item.getTitle();
                if (page != null && title != null && !title.trim().isEmpty())
                    chapters.add(new Chapter(title.trim(), page, depth));
            } catch (IOException | IllegalArgumentException ignored) {
                // A broken link should not hide its children or the rest of the book.
            }
            if (depth < 24) visit(document, item.getFirstChild(), pages, seen, chapters, depth + 1);
            item = item.getNextSibling();
        }
    }
}
