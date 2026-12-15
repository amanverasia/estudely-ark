package cc.esdy.ark;

import android.content.Context;
import android.content.res.Configuration;

import java.util.Locale;

/** Use the visitor's language, independently of the sharing phone's UI language. */
final class RoomText {
    enum Label {
        SHARED_LIBRARY(R.string.room_shelf), READ_OVER_LOCAL_WIFI(R.string.room_local),
        SEARCH_BOOKS_AND_CHAPTERS(R.string.room_titles), ALL_SUBJECTS(R.string.room_subjects),
        SEARCH(R.string.room_search), CLEAR_FILTERS(R.string.room_reset), RESULTS(R.string.room_results),
        NO_MATCHES(R.string.room_empty), READ(R.string.room_read), MAP_OF_INDIA(R.string.room_map),
        OPEN_MAP(R.string.room_open_map), DOWNLOAD(R.string.room_download), SHARED_FILES(R.string.room_files),
        BACK_TO_LIBRARY(R.string.room_back), BOOK_HOME(R.string.room_home), CONTENTS(R.string.room_contents),
        SEARCH_IN_THIS_BOOK(R.string.room_articles), NO_ARTICLES_FOUND(R.string.room_no_articles),
        NOT_SHARED(R.string.room_missing), BOOK_UNAVAILABLE(R.string.room_failed),
        PAGE_TOO_LARGE(R.string.room_too_large), USE_THE_FULL_ADDRESS(R.string.room_denied),
        GET_THE_ANDROID_APP(R.string.room_app), INSTALL_FROM_THE_NEARBY_PHONE(R.string.room_app_detail),
        DOWNLOAD_APK(R.string.room_apk), OPEN_THE_DOWNLOADED_APK_TO_INSTALL(R.string.room_install);

        final int id;
        Label(int id) { this.id = id; }
    }

    final String language;
    private final Context context;

    RoomText(Context app, String language) {
        this.language = language;
        if (app == null) {
            context = null;
        } else {
            Configuration config = new Configuration(app.getResources().getConfiguration());
            config.setLocale(Locale.forLanguageTag(language));
            context = app.createConfigurationContext(config);
        }
    }

    String get(Label label) {
        if (context != null) return context.getString(label.id);
        // Context-free protocol users (including the JVM suite) have no Android resource table.
        String key = label.name().replace('_', ' ');
        return key.charAt(0) + key.substring(1).toLowerCase(Locale.ROOT);
    }

    String subject(ModuleCatalog.Module module) {
        return context == null ? ModuleCatalog.titleFrom(module.id) : module.title(context);
    }

    static boolean prefersHindi(String languages) {
        if (languages == null || languages.length() > 512) return false;
        double best = 0;
        boolean hindi = false;
        for (String part : languages.toLowerCase(Locale.ROOT).split(",")) {
            String[] fields = part.trim().split(";", 2);
            String lang = fields[0].trim().split("-", 2)[0];
            if (!lang.equals("hi") && !lang.equals("en")) continue;
            double quality = 1;
            if (fields.length > 1) {
                String q = fields[1].trim();
                if (!q.startsWith("q=")) continue;
                try { quality = Double.parseDouble(q.substring(2)); }
                catch (NumberFormatException ignored) { continue; }
            }
            if (quality > best && quality <= 1) {
                best = quality;
                hindi = lang.equals("hi");
            }
        }
        return hindi;
    }
}
