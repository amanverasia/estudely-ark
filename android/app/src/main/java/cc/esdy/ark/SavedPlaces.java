package cc.esdy.ark;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.TreeMap;

/** Explicit named pins only. The caller supplies Context.getNoBackupFilesDir(), never the library folder. */
final class SavedPlaces {
    static final int MAX_NAME = 80, MAX_COUNT = 200;
    private static final Object LOCK = new Object(); // multiple map windows can edit the same file
    private final File file;

    SavedPlaces(File privateDirectory) {
        file = new File(privateDirectory, "map-places-v1");
    }

    static boolean validName(String name) {
        return !name.trim().isEmpty() && name.length() <= MAX_NAME && !name.matches("(?s).*\\p{Cntrl}.*");
    }

    Map<String, MapPoint> all() throws IOException {
        synchronized (LOCK) {
            Map<String, MapPoint> places = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            if (!file.exists()) return places;
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
                int count = in.readInt();
                if (count < 0 || count > MAX_COUNT) throw new IOException("Invalid place count");
                for (int i = 0; i < count; i++) {
                    String name = in.readUTF();
                    if (!validName(name) || places.containsKey(name)) throw new IOException("Invalid place name");
                    places.put(name, new MapPoint(in.readDouble(), in.readDouble(), in.readDouble()));
                }
                if (in.read() != -1) throw new IOException("Invalid place data");
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Invalid place coordinates", invalid);
            }
            return places;
        }
    }

    enum Change { SAVED, DUPLICATE, FULL, REMOVED, CHANGED }

    Change save(String name, MapPoint point) throws IOException {
        synchronized (LOCK) {
            if (!validName(name)) throw new IllegalArgumentException("Invalid place name");
            Map<String, MapPoint> places = all();
            if (places.containsKey(name)) return Change.DUPLICATE;
            if (places.size() >= MAX_COUNT) return Change.FULL;
            places.put(name, point);
            write(places);
            return Change.SAVED;
        }
    }

    Change remove(String name, MapPoint expected) throws IOException {
        synchronized (LOCK) {
            Map<String, MapPoint> places = all();
            MapPoint existing = places.remove(name);
            if (existing == null || existing.lat != expected.lat || existing.lon != expected.lon
                    || existing.zoom != expected.zoom) return Change.CHANGED;
            write(places);
            return Change.REMOVED;
        }
    }

    private void write(Map<String, MapPoint> places) throws IOException {
        File next = new File(file.getParentFile(), file.getName() + ".new");
        try {
            try (FileOutputStream stream = new FileOutputStream(next);
                 DataOutputStream out = new DataOutputStream(stream)) {
                out.writeInt(places.size());
                for (Map.Entry<String, MapPoint> entry : places.entrySet()) {
                    MapPoint point = entry.getValue();
                    out.writeUTF(entry.getKey());
                    out.writeDouble(point.lat);
                    out.writeDouble(point.lon);
                    out.writeDouble(point.zoom);
                }
                stream.getFD().sync();
            }
            Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(next.toPath());
        }
    }
}
