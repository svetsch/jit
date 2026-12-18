package jit.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstallationTest {
    @TempDir
    Path tmp;

    @Test
    void findsInstallationFolder() {
        assertEquals(Path.of("/opt/Jit"), Installation.rootOf(Installation.Platform.LINUX, Path.of("/opt/Jit/bin/Jit")));
        assertNull(Installation.rootOf(Installation.Platform.LINUX, Path.of("/opt/Jit/Jit")));
        assertEquals(Path.of("/Applications/Jit.app"), Installation.rootOf(Installation.Platform.MACOS,
                Path.of("/Applications/Jit.app/Contents/MacOS/Jit")));
        assertEquals(Path.of("/tools/Jit"), Installation.rootOf(Installation.Platform.WINDOWS,
                Path.of("/tools/Jit/Jit.exe")));
        assertEquals("x64", Installation.arch("amd64"));
        assertEquals("arm64", Installation.arch("aarch64"));
        assertNull(Installation.arch("ppc64le"));
        assertEquals(Installation.Platform.MACOS, Installation.platform("Mac OS X"));
        assertEquals(Installation.Platform.WINDOWS, Installation.platform("Windows 11"));
    }

    @Test
    void choosesPackage() {
        Release r = new Release("v2.0.0", Version.parse("2.0.0"), "v2.0.0", "", "", List.of(
                new Release.Asset("Jit-2.0.0-linux-x64.tar.gz", "u1", 1),
                new Release.Asset("Jit-2.0.0-macos-arm64.zip", "u2", 1)));
        Installation linux = new Installation(Installation.Platform.LINUX, "x64", Path.of("/opt/Jit/bin/Jit"));
        assertNull(linux.problem());
        assertEquals("u1", linux.assetFor(r).url());
        Installation mac = new Installation(Installation.Platform.MACOS, "arm64",
                Path.of("/Applications/Jit.app/Contents/MacOS/Jit"));
        assertEquals("u2", mac.assetFor(r).url());
        Installation dev = new Installation(Installation.Platform.LINUX, "x64", null);
        assertNotNull(dev.problem());
        assertNull(dev.assetFor(r));
    }

    @Test
    void unzipsWithEitherSeparatorAndRejectsEscapes() throws IOException {
        Path zip = tmp.resolve("a.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            entry(out, "Jit\\app\\jit.jar", "jar");
            entry(out, "Jit/Jit.exe", "exe");
        }
        Path dest = tmp.resolve("out");
        Installation.unzip(zip, dest);
        assertEquals("jar", Files.readString(dest.resolve("Jit/app/jit.jar")));
        assertEquals(dest.resolve("Jit"), Installation.single(dest));

        Path evil = tmp.resolve("evil.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(evil))) {
            entry(out, "../escape.txt", "x");
        }
        assertThrows(IOException.class, () -> Installation.unzip(evil, tmp.resolve("out2")));
        assertFalse(Files.exists(tmp.resolve("escape.txt")));
    }

    private static void entry(ZipOutputStream out, String name, String content) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(content.getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
    }

    /** Runs the real Unix update script against a fake installation. */
    @Test
    void unixScriptReplacesInstallationAndKeepsPortableSettings() throws Exception {
        assumeTrue(Installation.platform(System.getProperty("os.name")) == Installation.Platform.LINUX);
        Path root = tmp.resolve("apps/Jit");
        Path marker = tmp.resolve("started.txt");
        writeLauncher(root, "old", marker);
        Files.writeString(root.resolve("bin/jit.properties"), "theme=dark\n");
        Files.writeString(root.resolve("lib/old-only.txt"), "gone");

        Path staging = tmp.resolve("apps/.jit-update-2.0.0");
        Path newRoot = staging.resolve("Jit");
        writeLauncher(newRoot, "new", marker);

        Path script = tmp.resolve("update.sh");
        Files.writeString(script, Installation.UNIX_SCRIPT);
        Process waitFor = new ProcessBuilder("sleep", "1").start();
        Process p = new ProcessBuilder("/bin/sh", script.toString(), Long.toString(waitFor.pid()), root.toString(),
                newRoot.toString(), staging.toString(), "bin/jit.properties", "exec",
                root.resolve("bin/Jit").toString()).redirectErrorStream(true).start();
        assertTrue(p.waitFor(30, TimeUnit.SECONDS));
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.exitValue(), out);

        assertEquals("new", Files.readString(root.resolve("lib/version.txt")));
        assertEquals("theme=dark\n", Files.readString(root.resolve("bin/jit.properties")));
        assertFalse(Files.exists(root.resolve("lib/old-only.txt")));
        assertFalse(Files.exists(staging));
        try (var s = Files.list(tmp.resolve("apps"))) {
            assertEquals(List.of(root), s.toList());
        }
        for (int i = 0; i < 50 && !Files.exists(marker); i++) {
            Thread.sleep(100);
        }
        assertEquals("new", Files.readString(marker).strip());
    }

    private static void writeLauncher(Path root, String version, Path marker) throws IOException {
        Files.createDirectories(root.resolve("bin"));
        Files.createDirectories(root.resolve("lib"));
        Files.writeString(root.resolve("lib/version.txt"), version);
        Path launcher = root.resolve("bin/Jit");
        try (OutputStream o = Files.newOutputStream(launcher)) {
            o.write(("#!/bin/sh\necho " + version + " > '" + marker + "'\n").getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(launcher.toFile().setExecutable(true));
    }
}
