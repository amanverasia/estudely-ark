package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.Assume;
import org.junit.Test;

/**
 * A throwaway ed25519 key signs a tiny MANIFEST.tsv the way the release does
 * (`ssh-keygen -Y sign -n estudely-ark`). The signature verifies with that key's public blob but is
 * rejected by the key built into the app. The private key lives only in a temp folder and is deleted.
 */
public class SshSigImportFixtureTest {
    @Test public void throwawayKeySignatureVerifiesButTheReleaseKeyRejectsIt() throws Exception {
        Path dir = Files.createTempDirectory("ark-sshsig");
        try {
            Path key = dir.resolve("id_ed25519");
            Path manifest = dir.resolve("MANIFEST.tsv");
            byte[] message = "Core/01-General-Knowledge/a.zim\t3\tabc\n".getBytes(StandardCharsets.UTF_8);
            Files.write(manifest, message);

            run(dir, "ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key.toString());
            run(dir, "ssh-keygen", "-Y", "sign", "-f", key.toString(), "-n", SshSig.NAMESPACE, manifest.toString());

            String signature = new String(Files.readAllBytes(dir.resolve("MANIFEST.tsv.sig")),
                    StandardCharsets.US_ASCII);
            String publicLine = new String(Files.readAllBytes(dir.resolve("id_ed25519.pub")),
                    StandardCharsets.UTF_8).trim();
            byte[] publicBlob = Base64.getDecoder().decode(publicLine.split(" ")[1]);

            SshSig.verify(message, signature, publicBlob, SshSig.NAMESPACE);
            assertThrows(SecurityException.class,
                    () -> SshSig.verify(message, signature, SshSig.releaseKey(), SshSig.NAMESPACE));
        } finally {
            deleteTree(dir);
        }
    }

    private static void run(Path dir, String... command) throws Exception {
        Process process;
        try {
            process = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
        } catch (IOException e) {
            Assume.assumeNoException("ssh-keygen is not available", e);
            return;
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int code = process.waitFor();
        assertEquals("command failed: " + String.join(" ", command) + "\n" + output, 0, code);
    }

    private static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) Files.deleteIfExists(p);
        }
    }
}
