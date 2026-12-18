package jit.update;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The running native Jit installation (made by jpackage) and how to replace it with a newer release: the package of
 * the release is downloaded and unpacked next to it, then a small script waits for Jit to exit, swaps the files and
 * starts the new version. A Windows installation made by the MSI installer is upgraded with the new MSI instead.
 */
public final class Installation {
    /** The portable settings file, kept when the installation is replaced. */
    static final String PORTABLE_SETTINGS = "jit.properties";

    public enum Platform { WINDOWS, LINUX, MACOS, OTHER }

    private final Platform platform;
    private final String arch;
    /** Folder {@code Jit} (Windows, Linux) or {@code Jit.app} (macOS); {@code null} when not a native install. */
    private final Path root;
    private final Path launcher;
    private final String problem;

    Installation(Platform platform, String arch, Path launcher) {
        this.platform = platform;
        this.arch = arch;
        this.launcher = launcher;
        Path r = null;
        String p = null;
        if (launcher == null) {
            p = "This copy of Jit is not an installed application (it runs from a jar or a development build), "
                    + "so it cannot update itself. Download the new version from the release page.";
        } else {
            r = rootOf(platform, launcher);
            if (r == null) {
                p = "Jit could not find its installation folder (" + launcher + ").";
            } else if (platform == Platform.OTHER) {
                p = "Updates are only available for Windows, Linux and macOS.";
            } else if (arch == null) {
                p = "No Jit package is built for this processor (" + System.getProperty("os.arch") + ").";
            }
        }
        this.root = r;
        this.problem = p;
    }

    /** The installation this JVM runs from. */
    public static Installation current() {
        String app = System.getProperty("jpackage.app-path");
        Path launcher = app == null || app.isBlank() ? null : Path.of(app).toAbsolutePath().normalize();
        return new Installation(platform(System.getProperty("os.name", "")), arch(System.getProperty("os.arch", "")),
                launcher);
    }

    static Platform platform(String osName) {
        String os = osName.toLowerCase(Locale.ROOT);
        if (os.startsWith("windows")) {
            return Platform.WINDOWS;
        }
        if (os.startsWith("mac") || os.startsWith("darwin")) {
            return Platform.MACOS;
        }
        if (os.startsWith("linux")) {
            return Platform.LINUX;
        }
        return Platform.OTHER;
    }

    static String arch(String osArch) {
        return switch (osArch.toLowerCase(Locale.ROOT)) {
            case "amd64", "x86_64", "x64" -> "x64";
            case "aarch64", "arm64" -> "arm64";
            default -> null;
        };
    }

    /** Installation folder of a launcher: Jit/Jit.exe, Jit/bin/Jit or Jit.app/Contents/MacOS/Jit. */
    static Path rootOf(Platform platform, Path launcher) {
        Path dir = launcher.getParent();
        if (dir == null) {
            return null;
        }
        return switch (platform) {
            case WINDOWS -> dir;
            case LINUX -> "bin".equals(name(dir)) ? dir.getParent() : null;
            case MACOS -> {
                Path contents = dir.getParent();
                Path app = contents == null ? null : contents.getParent();
                yield "MacOS".equals(name(dir)) && "Contents".equals(name(contents)) && app != null
                        && name(app).endsWith(".app") ? app : null;
            }
            case OTHER -> dir;
        };
    }

    private static String name(Path p) {
        return p == null || p.getFileName() == null ? "" : p.getFileName().toString();
    }

    public Platform platform() {
        return platform;
    }

    public Path root() {
        return root;
    }

    /** Why this installation cannot update itself, or {@code null} when it can. */
    public String problem() {
        return problem;
    }

    /** File name ending of the portable package for this platform, e.g. {@code -windows-x64.zip}. */
    public String packageSuffix() {
        return switch (platform) {
            case WINDOWS -> "-windows-" + arch + ".zip";
            case LINUX -> "-linux-" + arch + ".tar.gz";
            case MACOS -> "-macos-" + arch + ".zip";
            case OTHER -> null;
        };
    }

    /**
     * Whether this Windows installation was most likely made by the MSI installer: it installs per user into the
     * local application data folder, while the portable zip is usually unpacked somewhere else.
     */
    public boolean isMsiInstall() {
        if (platform != Platform.WINDOWS || root == null) {
            return false;
        }
        for (String env : new String[]{"LOCALAPPDATA", "ProgramFiles", "ProgramFiles(x86)"}) {
            String v = System.getenv(env);
            if (v != null && !v.isBlank()
                    && root.toString().toLowerCase(Locale.ROOT).startsWith(Path.of(v).toAbsolutePath().toString()
                    .toLowerCase(Locale.ROOT) + "\\")) {
                return true;
            }
        }
        return false;
    }

    /** The package of {@code release} to install here, or {@code null} when it has none for this platform. */
    public Release.Asset assetFor(Release release) {
        if (problem != null) {
            return null;
        }
        if (isMsiInstall()) {
            Release.Asset msi = release.asset("-windows-" + arch + ".msi");
            if (msi != null) {
                return msi;
            }
        }
        return release.asset(packageSuffix());
    }

    /** Checks that the files can be replaced, returning a reason when they cannot. */
    public String writeProblem(Release.Asset asset) {
        if (asset.name().toLowerCase(Locale.ROOT).endsWith(".msi")) {
            return null;
        }
        Path parent = root.getParent();
        if (!Files.isWritable(root) || (platform != Platform.WINDOWS && (parent == null || !Files.isWritable(parent)))) {
            return "Jit has no permission to replace its files in " + (platform == Platform.WINDOWS ? root : parent)
                    + ". Download the new version from the release page and install it yourself.";
        }
        return null;
    }

    // ------------------------------------------------------------------ install

    /**
     * Unpacks {@code downloaded} and starts the script that replaces this installation once process {@code pid}
     * (this Jit) has exited. The caller exits right after.
     */
    public void install(Release release, Path downloaded, long pid) throws IOException {
        Path work = downloaded.getParent();
        if (downloaded.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".msi")) {
            Path script = writeScript(work, "update.ps1", WINDOWS_SCRIPT);
            start(work, powershell(script, pid, "", root.toString(), launcher.toString(), downloaded.toString()));
            return;
        }
        // unpack next to the installation on Linux / macOS, so the new folder can be moved into place
        Path staging = platform == Platform.WINDOWS ? work.resolve("new")
                : root.getParent().resolve(".jit-update-" + release.version());
        deleteTree(staging);
        Files.createDirectories(staging);
        Path newRoot;
        try {
            unpack(downloaded, staging);
            newRoot = single(staging);
            if (!Files.isRegularFile(newRoot.resolve(root.relativize(launcher).toString()))) {
                throw new IOException("The package " + downloaded.getFileName() + " does not contain "
                        + root.relativize(launcher) + ".");
            }
        } catch (IOException e) {
            deleteTree(staging);
            throw e;
        }
        if (platform == Platform.WINDOWS) {
            Path script = writeScript(work, "update.ps1", WINDOWS_SCRIPT);
            start(work, powershell(script, pid, newRoot.toString(), root.toString(), launcher.toString(), ""));
        } else {
            Path script = writeScript(work, "update.sh", UNIX_SCRIPT);
            String settings = root.relativize(launcher.getParent().resolve(PORTABLE_SETTINGS)).toString();
            start(work, List.of("nohup", "/bin/sh", script.toString(), Long.toString(pid), root.toString(),
                    newRoot.toString(), staging.toString(), settings, platform == Platform.MACOS ? "open" : "exec",
                    launcher.toString()));
        }
    }

    private static List<String> powershell(Path script, long pid, String source, String target, String launcher,
                                           String msi) {
        List<String> cmd = new ArrayList<>(List.of("powershell.exe", "-NoProfile", "-NonInteractive",
                "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden", "-File", script.toString(),
                "-ProcessId", Long.toString(pid), "-Target", target, "-Launcher", launcher));
        if (!source.isEmpty()) {
            cmd.addAll(List.of("-Source", source));
        }
        if (!msi.isEmpty()) {
            cmd.addAll(List.of("-Msi", msi));
        }
        return cmd;
    }

    private static void start(Path work, List<String> cmd) throws IOException {
        Path log = work.resolve("update.log");
        new ProcessBuilder(cmd)
                .directory(work.toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
    }

    private static Path writeScript(Path work, String name, String content) throws IOException {
        Path script = work.resolve(name);
        // PowerShell 5 reads a file without byte order mark as ANSI: keep the scripts ASCII
        Files.writeString(script, content.replace("\n", name.endsWith(".ps1") ? "\r\n" : "\n"),
                StandardCharsets.US_ASCII);
        return script;
    }

    private void unpack(Path archive, Path dest) throws IOException {
        String n = archive.getFileName().toString().toLowerCase(Locale.ROOT);
        if (n.endsWith(".tar.gz") || n.endsWith(".tgz")) {
            run(List.of("tar", "-xzf", archive.toString(), "-C", dest.toString()));
        } else if (platform == Platform.MACOS) {
            // ditto keeps permissions and the symbolic links inside the app bundle
            run(List.of("ditto", "-x", "-k", archive.toString(), dest.toString()));
        } else {
            unzip(archive, dest);
        }
    }

    /** Unpacks a zip; Windows PowerShell 5 writes {@code \} as separator, which is accepted too. */
    static void unzip(Path archive, Path dest) throws IOException {
        Path base = dest.toAbsolutePath().normalize();
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(archive))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                String entry = e.getName().replace('\\', '/');
                Path target = base.resolve(entry).normalize();
                if (!target.startsWith(base) || target.equals(base)) {
                    if (target.equals(base)) {
                        continue;
                    }
                    throw new IOException("Unsafe path in the package: " + e.getName());
                }
                if (entry.endsWith("/")) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void run(List<String> cmd) throws IOException {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out;
        try (InputStream in = p.getInputStream()) {
            out = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try {
            if (p.waitFor() != 0) {
                throw new IOException(String.join(" ", cmd) + " failed:\n" + out.strip());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        }
    }

    /** The only folder inside {@code dir} (the packages hold one top folder: Jit or Jit.app). */
    static Path single(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            List<Path> dirs = s.filter(Files::isDirectory).toList();
            if (dirs.size() != 1) {
                throw new IOException("Unexpected package layout in " + dir);
            }
            return dirs.get(0);
        }
    }

    public static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    // ------------------------------------------------------------------ scripts

    /** Arguments: pid, installation folder, new folder, staging folder, settings file (relative), open|exec, launcher. */
    static final String UNIX_SCRIPT = """
            #!/bin/sh
            # Jit updater: waits for Jit to exit, swaps the installation folder and starts the new version.
            pid="$1"; root="$2"; new="$3"; staging="$4"; settings="$5"; how="$6"; launcher="$7"
            n=0
            while kill -0 "$pid" 2>/dev/null && [ "$n" -lt 600 ]; do sleep 0.2; n=$((n + 1)); done
            old="$root.old.$$"
            if mv "$root" "$old"; then
              if mv "$new" "$root"; then
                if [ -f "$old/$settings" ]; then cp -p "$old/$settings" "$root/$settings"; fi
                rm -rf "$old"
                echo "Updated $root"
              else
                echo "Could not move the new version into place, restoring the old one"
                mv "$old" "$root"
              fi
            else
              echo "Could not move $root aside"
            fi
            rm -rf "$staging"
            if [ "$how" = open ]; then
              xattr -dr com.apple.quarantine "$root" 2>/dev/null
              open "$root"
            else
              "$launcher" >/dev/null 2>&1 &
            fi
            """;

    /** Parameters: see {@link #powershell}. Without -Msi the files of -Source are mirrored into -Target. */
    static final String WINDOWS_SCRIPT = """
            # Jit updater: waits for Jit to exit, replaces its files and starts the new version.
            param([int]$ProcessId, [string]$Target, [string]$Launcher, [string]$Source = '', [string]$Msi = '')
            try { Wait-Process -Id $ProcessId -Timeout 120 -ErrorAction SilentlyContinue } catch { }
            Start-Sleep -Milliseconds 500
            if ($Msi -ne '') {
              $p = Start-Process -FilePath 'msiexec.exe' -ArgumentList @('/i', ('"' + $Msi + '"'), '/passive', '/norestart') -Wait -PassThru
              "msiexec exit code $($p.ExitCode)"
            } else {
              for ($k = 0; $k -lt 10; $k++) {
                # the portable settings file is excluded, so it is neither overwritten nor deleted
                robocopy $Source $Target /MIR /XF jit.properties /R:2 /W:1 /NP /NFL /NDL
                "robocopy exit code $LASTEXITCODE"
                if ($LASTEXITCODE -lt 8) { break }
                Start-Sleep -Seconds 2
              }
              Remove-Item -LiteralPath $Source -Recurse -Force -ErrorAction SilentlyContinue
            }
            if (Test-Path -LiteralPath $Launcher) { Start-Process -FilePath $Launcher }
            """;
}
