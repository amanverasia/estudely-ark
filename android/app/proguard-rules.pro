# The bundled native libraries resolve classes, callbacks and field names
# outside the Java call graph. Keep their generated bindings intact.
-keep class org.kiwix.libzim.** { *; }
-keep class org.libtorrent4j.** { *; }

# PDFBox probes for this optional JPEG 2000 plug-in. Only PdfRenderer draws images;
# the PDFBox worker reads page text and bookmark destinations.
-dontwarn com.gemalto.jp2.JP2Decoder
