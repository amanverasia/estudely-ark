package cc.esdy.ark;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Two signed, miniature releases per test. The throwaway signing key never leaves memory. */
public class EditionUpgradeTest {
    private static final String DIR = "Core/01-General-Knowledge/";
    private static final String SAME = DIR + "same.zim", OLD = DIR + "old.pdf", RENAMED = DIR + "new.pdf";
    private static final String CHANGED = DIR + "guide.pdf", NEW = DIR + "fresh.zim", RETIRED = DIR + "gone.zim";
    private static final String MAP = "Core/05-Maps/Desktop-Map";
    private static final String LIST = "MANIFEST.tsv", SIG = LIST + ".sig";
    private static final EditionStager.Progress GO = (phase, path, done, total) -> {};
    private static final LibraryMover.Commit NEVER = () -> fail("Unexpected write or commit");

    @Rule public final TemporaryFolder temp = new TemporaryFolder();
    private final Signer signer = new Signer();
    private final List<String> events = new ArrayList<>();
    private Folder old, target;
    private EditionPlan plan;
    private Path library;

    @Before public void editions() throws Exception {
        old = new Folder().add(SAME, "guide").add(OLD, "pages").add(CHANGED, "old!").add(RETIRED, "out");
        target = new Folder().add(SAME, "guide").add(RENAMED, "pages").add(CHANGED, "new!").add(NEW, "fresh!");
        signer.sign(old);
        signer.sign(target);
        library = temp.getRoot().toPath().resolve("library");
        plan = compare();
    }

    private EditionPlan compare() throws Exception {
        return signer.pin(target).compare(old, target, target.index(), () -> false);
    }

    private EditionStager review(String... paths) throws IOException {
        return new EditionStager(plan, library.toFile(), new LinkedHashSet<>(List.of(paths)));
    }

    private void install(EditionStager stage, EditionStager.Progress progress) throws Exception {
        stage.install(old, stage.peakExtra, false, progress, () -> events.add("prepare"), () -> events.add("commit"));
    }

    private String read(String path) throws IOException {
        return new String(Files.readAllBytes(library.resolve(path)), UTF_8);
    }

    @Test public void realReleasePinsAreTheSignedTestResources() throws Exception {
        PackImport.Opener assets = name -> getClass().getResourceAsStream("/" + name);
        PackImport.Manifest actual = PackImport.readAndVerify(assets, SshSig.releaseKey());
        Map<String, Long> index = new LinkedHashMap<>();
        for (PackImport.Entry entry : actual.entries.values()) index.put(entry.path, entry.bytes);
        index.put(LIST, (long) actual.bytes.length);
        index.put(SIG, (long) actual.signature.getBytes(UTF_8).length);
        assertArrayEquals(actual.bytes, EditionPlan.CURRENT.target(assets, index).bytes);
    }

    @Test public void previewDistinguishesSignedContentFromNamesAndKeepsReaderHints() throws Exception {
        assertEquals(5, plan.bytes(EditionPlan.Kind.SAME));
        assertEquals(5, plan.bytes(EditionPlan.Kind.RENAMED));
        assertEquals(4, plan.bytes(EditionPlan.Kind.REPLACED));
        assertEquals(6, plan.bytes(EditionPlan.Kind.MISSING));
        assertEquals(3, plan.bytes(EditionPlan.Kind.RETIRED));
        assertEquals(OLD, plan.change(RENAMED).copyFrom);
        assertNull(plan.change(CHANGED).copyFrom);
        assertNull(plan.change(RETIRED));
        assertTrue(plan.readerHints(Set.of(SAME, CHANGED)).isEmpty());
        assertEquals(Set.of(EditionPlan.hash(old.data.get(LIST)) + "\t" + EditionPlan.hash(target.data.get(LIST))
                + "\t" + OLD + "\t" + RENAMED + "\t5\t" + EditionPlan.hash(old.data.get(OLD))),
                plan.readerHints(Set.of(RENAMED)));
        assertThrows(IOException.class, () -> review(CHANGED));
        assertThrows(IOException.class, () -> review(NEW));
        assertFalse(Files.exists(library));
        assertFalse(old.opens.containsKey(OLD)); // The preview never reads gigabytes of candidate data.

        target.add(DIR + "also.pdf", "pages");
        signer.sign(target);
        assertTrue(compare().readerHints(Set.of(RENAMED)).isEmpty()); // Ambiguous destination.
    }

    @Test public void missingPhysicalFilesAndPartialMapsCannotBeMarkedReady() throws Exception {
        old.add(MAP + "/india.pmtiles", "tiles").add(MAP + "/index.html", "viewer");
        target.add(MAP + "/india.pmtiles", "tiles").add(MAP + "/index.html", "viewer");
        signer.sign(old);
        signer.sign(target);
        Map<String, Long> index = target.index();
        ModuleCatalog catalog = ModuleCatalog.build(new ArrayList<>(index.keySet()), new ArrayList<>(index.values()));
        assertEquals(Set.of(MAP + "/india.pmtiles", MAP + "/index.html"), compare().paths(catalog, Set.of(MAP)));
        old.data.remove(MAP + "/index.html");
        old.add(OLD, "truncated");
        EditionPlan partial = compare();
        assertEquals(EditionPlan.Kind.MISSING, partial.change(RENAMED).kind);
        assertThrows(IOException.class, () -> partial.paths(catalog, Set.of(MAP)));
        assertThrows(IOException.class, () -> partial.paths(catalog, Set.of(SAME, CHANGED)));
        assertThrows(IOException.class, () -> partial.paths(catalog, Set.of("Core/01-General-Knowledge")));
        assertEquals(Set.of(SAME), partial.paths(catalog, Set.of(SAME)));
    }

    @Test public void aSingleBookBesideThisEditionsSignedListIsUsableToday() throws Exception {
        Folder partial = new Folder().add(SAME, "guide");
        partial.data.put(LIST, target.data.get(LIST));
        partial.data.put(SIG, target.data.get(SIG));
        plan = signer.pin(target).compare(partial, target, target.index(), () -> false);
        assertEquals(plan.pin.manifest, plan.sourceId);
        assertEquals(5, plan.bytes(EditionPlan.Kind.SAME));
        assertEquals(15, plan.bytes(EditionPlan.Kind.MISSING));
        EditionStager stage = review(SAME);
        stage.install(partial, stage.peakExtra, false, GO, () -> {}, () -> events.add("commit"));
        assertEquals("guide", read(SAME));
        assertEquals(List.of("commit"), events);
    }

    @Test public void aSignedDriveWithoutWholeSubjectsCanBeComparedForBooksButNotHalfAMap() throws Exception {
        String tiles = MAP + "/india.pmtiles";
        target.add(tiles, "tiles").add(MAP + "/index.html", "viewer");
        signer.sign(target);
        Folder partial = new Folder().add(SAME, "guide").add(RENAMED, "pages").add(tiles, "tiles");
        partial.data.put(LIST, target.data.get(LIST));
        partial.data.put(SIG, target.data.get(SIG));
        Map<String, Long> index = target.index();
        ModuleCatalog catalog = ModuleCatalog.build(new ArrayList<>(index.keySet()), new ArrayList<>(index.values()));
        PackImport.Manifest signed = PackImport.readAndVerify(partial, signer.pub);
        PackImport.checkCompatible(signed, index);
        List<PackImport.SubjectPlan> rows = PackImport.plan(signed, catalog, library.toFile(), partial, Set.of());
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(p -> p.status == PackImport.Status.MISSING_ON_SOURCE));

        EditionPlan reuse = signer.pin(target).compare(partial, target, index, () -> false);
        assertEquals(Set.of(SAME, RENAMED), reuse.paths(catalog, Set.of(SAME, RENAMED)));
        assertFalse(reuse.available(catalog.find(MAP)));
        assertFalse(Files.exists(library)); // Comparing never chooses or installs anything.
    }

    @Test public void bothSignaturesTargetDigestAndTorrentAreRequired() throws Exception {
        EditionPlan.Pin trusted = signer.pin(target);
        Map<String, Long> index = target.index();
        index.put(SAME, 4L);
        assertThrows(IOException.class, () -> trusted.compare(old, target, index, () -> false));
        // A valid new signature with the same paths and lengths cannot switch the app's pinned target.
        target.add(SAME, "other");
        signer.sign(target);
        assertThrows(SecurityException.class, () -> trusted.compare(old, target, target.index(), () -> false));
        old.data.get(LIST)[0] ^= 1;
        assertThrows(SecurityException.class, this::compare);
        new Signer().sign(old);
        assertThrows(SecurityException.class, this::compare);
        assertThrows(SecurityException.class, () -> EditionPlan.CURRENT.target(target, target.index()));
    }

    @Test public void signedDriveSwapAfterReviewStopsBeforePreparation() throws Exception {
        EditionStager stage = review(SAME);
        old.add(RETIRED, "different release");
        signer.sign(old);
        assertThrows(SecurityException.class, () -> install(stage, GO));
        assertTrue(events.isEmpty());
        assertFalse(Files.exists(library));
    }

    @Test public void addsOnlySelectedBytesAndTargetMetadataThenCommitsOnce() throws Exception {
        Files.createDirectories(library.resolve(DIR));
        Files.write(library.resolve(SAME), "guide".getBytes(UTF_8));
        Files.write(library.resolve("other"), "keep".getBytes(UTF_8));
        EditionStager stage = review(SAME, RENAMED);
        assertEquals(5, stage.localBytes);
        assertEquals(5 + target.size(LIST) + target.size(SIG), stage.copyBytes);
        assertEquals(stage.copyBytes + LibraryMover.MARGIN_BYTES, stage.peakExtra);
        stage.install(old, stage.peakExtra, false, GO, () -> events.add("prepare"), () -> {
            assertEquals("pages", read(RENAMED));
            assertArrayEquals(target.data.get(LIST), Files.readAllBytes(library.resolve(LIST)));
            assertArrayEquals(target.data.get(SIG), Files.readAllBytes(library.resolve(SIG)));
            events.add("commit");
        });
        assertEquals(List.of("prepare", "commit"), events);
        assertFalse(old.opens.containsKey(SAME));
        assertEquals("keep", read("other"));
        assertFalse(Files.exists(library.resolve(OLD)));
        assertFalse(Files.exists(library.resolve(CHANGED)));
        assertEquals("pages", new String(old.data.get(OLD), UTF_8));
    }

    @Test public void peakIncludesBothMetadataFilesAndRoomForTheOldCopy() throws Exception {
        EditionStager stage = review(SAME, RENAMED);
        long free = LibraryMover.MARGIN_BYTES + 10 + target.size(LIST) + target.size(SIG) - 1;
        assertThrows(EditionStager.Space.class, () -> stage.install(old, free, false, GO, NEVER, NEVER));
        assertFalse(Files.exists(library));
    }

    @Test public void interruptedCopyReusesOnlyCompleteFilesAndChecksThemAgain() throws Exception {
        EditionStager stage = review(SAME, RENAMED);
        assertThrows(InterruptedException.class, () -> install(stage, (phase, path, done, total) -> {
            if (phase == EditionStager.Phase.COPY && RENAMED.equals(path) && done == total)
                throw new InterruptedException();
        }));
        assertFalse(Files.exists(library.resolve(SAME)));
        assertFalse(Files.exists(library.resolve(LIST)));
        assertEquals(List.of("prepare"), events);
        plan = compare(); // Reopen, reselect and review, as after a phone restart.
        EditionStager retry = review(SAME, RENAMED);
        assertEquals(stage.copyBytes - 5, retry.stagedBytes);
        assertEquals(5, retry.copyBytes);
        Set<String> checked = new LinkedHashSet<>();
        install(retry, (phase, path, done, total) -> {
            if (phase == EditionStager.Phase.VERIFY) checked.add(path);
        });
        assertEquals(Set.of(SAME, RENAMED, LIST, SIG), checked);
        assertEquals(1, old.opens.get(SAME).intValue());
        assertEquals(2, old.opens.get(OLD).intValue());
        assertEquals(List.of("prepare", "prepare", "commit"), events);
    }

    @Test public void damagedSourceNeverPublishesEvenTheGoodFile() throws Exception {
        old.unknownSize = true;
        for (String bad : List.of("short", "pages-and-more", "")) {
            old.add(OLD, bad); // "short" has the expected length and the wrong digest.
            plan = compare();
            assertThrows(EditionStager.Damaged.class, () -> install(review(SAME, RENAMED), GO));
            assertFalse(Files.exists(library.resolve(SAME)));
            assertFalse(Files.exists(library.resolve(RENAMED)));
            assertFalse(events.contains("commit"));
        }
        EditionStager.discard(library.toFile(), plan.pin);
        assertEquals(0, review(SAME, RENAMED).stagedBytes);
    }

    @Test public void corruptStagingIsRejectedOnReadBackAndCanBeRepaired() throws Exception {
        assertThrows(InterruptedException.class, () -> install(review(SAME), (phase, path, done, total) -> {
            if (phase == EditionStager.Phase.VERIFY) throw new InterruptedException();
        }));
        try (Stream<Path> files = Files.walk(library)) {
            Path staged = files.filter(p -> Files.isRegularFile(p) && p.toFile().length() == 5)
                    .findFirst().orElseThrow(AssertionError::new);
            Files.write(staged, "wrong".getBytes(UTF_8));
        }
        assertThrows(EditionStager.Damaged.class, () -> install(review(SAME), GO));
        assertFalse(events.contains("commit"));
        assertFalse(Files.exists(library.resolve(SAME)));
        assertEquals(5, review(SAME).copyBytes);
        install(review(SAME), GO);
        assertEquals("guide", read(SAME));
    }

    @Test public void deathAtTheReadySetEditAllowsAdoptionWithoutCopyingTwice() throws Exception {
        EditionStager stage = review(SAME, RENAMED);
        assertThrows(IOException.class, () -> stage.install(old, Long.MAX_VALUE, false, GO, () -> {},
                () -> { throw new IOException("interrupted before ready edit"); }));
        EditionStager retry = review(SAME, RENAMED);
        assertEquals(0, retry.copyBytes);
        assertEquals(stage.copyBytes, retry.localBytes);
        install(retry, GO);
        assertEquals(1, old.opens.get(OLD).intValue());
        assertEquals(1, old.opens.get(SAME).intValue());
        assertEquals(List.of("prepare", "commit"), events);
    }

    @Test public void noReplacementEvenForSameLengthConflictAndNoLinkTraversal() throws Exception {
        Files.createDirectories(library.resolve(DIR));
        Files.write(library.resolve(SAME), "other".getBytes(UTF_8));
        assertThrows(EditionStager.Conflict.class, () -> install(review(SAME, RENAMED), GO));
        assertEquals("other", read(SAME));
        assertFalse(Files.exists(library.resolve(RENAMED)));
        EditionStager.discard(library.toFile(), plan.pin);
        Path link = library.resolve(RENAMED);
        Files.createSymbolicLink(link, library.resolve(SAME));
        try {
            assertThrows(IOException.class, () -> review(RENAMED));
            assertEquals("other", read(SAME));
        } finally { Files.delete(link); }
    }

    private static final class Folder implements PackImport.Source {
        final Map<String, byte[]> data = new LinkedHashMap<>();
        final Map<String, Integer> opens = new LinkedHashMap<>();
        boolean unknownSize;

        Folder add(String name, String content) {
            data.put(name, content.getBytes(UTF_8));
            return this;
        }

        Map<String, Long> index() {
            Map<String, Long> sizes = new LinkedHashMap<>();
            data.forEach((path, bytes) -> sizes.put(path, (long) bytes.length));
            return sizes;
        }

        @Override public InputStream open(String path) throws IOException {
            if (!exists(path)) throw new IOException(path);
            opens.merge(path, 1, Integer::sum);
            return new ByteArrayInputStream(data.get(path));
        }
        @Override public boolean exists(String path) { return data.containsKey(path); }
        @Override public long size(String path) { return unknownSize ? -1 : data.get(path).length; }
    }

    /** OpenSSH SSHSIG v1, Ed25519 and SHA-512, just like the release. No external program or key file. */
    private static final class Signer {
        private final Ed25519PrivateKeyParameters secret = new Ed25519PrivateKeyParameters(new SecureRandom());
        private final byte[] type = "ssh-ed25519".getBytes(UTF_8);
        private final byte[] pub = strings(type, secret.generatePublicKey().getEncoded());

        EditionPlan.Pin pin(Folder f) {
            return new EditionPlan.Pin(pub, EditionPlan.hash(f.data.get(LIST)), EditionPlan.hash(f.data.get(SIG)));
        }

        void sign(Folder folder) throws Exception {
            StringBuilder text = new StringBuilder("# path\tbytes\tsha256\n");
            folder.data.forEach((name, bytes) -> {
                if (!name.equals(LIST) && !name.equals(SIG))
                    text.append(name).append('\t').append(bytes.length).append('\t')
                            .append(EditionPlan.hash(bytes)).append('\n');
            });
            folder.add(LIST, text.toString());
            byte[] magic = "SSHSIG".getBytes(UTF_8), namespace = SshSig.NAMESPACE.getBytes(UTF_8);
            byte[] empty = new byte[0], hash = "sha512".getBytes(UTF_8);
            byte[] digest = MessageDigest.getInstance("SHA-512").digest(folder.data.get(LIST));
            Ed25519Signer signer = new Ed25519Signer();
            signer.init(true, secret);
            signer.update(magic, 0, magic.length);
            byte[] fields = strings(namespace, empty, hash, digest);
            signer.update(fields, 0, fields.length);
            ByteArrayOutputStream packet = new ByteArrayOutputStream();
            packet.write(magic);
            new DataOutputStream(packet).writeInt(1);
            packet.write(strings(pub, namespace, empty, hash, strings(type, signer.generateSignature())));
            folder.add(SIG, "-----BEGIN SSH SIGNATURE-----\n"
                    + Base64.getEncoder().encodeToString(packet.toByteArray()) + "\n-----END SSH SIGNATURE-----\n");
        }

        private static byte[] strings(byte[]... values) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                for (byte[] value : values) {
                    out.writeInt(value.length);
                    out.write(value);
                }
            } catch (IOException impossible) { throw new AssertionError(impossible); }
            return bytes.toByteArray();
        }
    }
}
