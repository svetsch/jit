package jit.update;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.DoubleConsumer;

import jit.BuildInfo;

/** Looks up the latest Jit release on GitHub and downloads its packages. */
public final class UpdateChecker {
    public static final String REPOSITORY = "svetsch/jit";
    public static final String RELEASES_PAGE = "https://github.com/" + REPOSITORY + "/releases";
    private static final String LATEST = "https://api.github.com/repos/" + REPOSITORY + "/releases/latest";

    private UpdateChecker() {
    }

    private static HttpClient client() {
        return HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .proxy(ProxySelector.getDefault())
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    private static String userAgent() {
        return "Jit/" + BuildInfo.version();
    }

    /** The latest published (non pre-release) release. */
    public static Release latest() throws IOException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(LATEST))
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", userAgent())
                .timeout(Duration.ofSeconds(30))
                .GET().build();
        HttpResponse<String> res;
        try {
            res = client().send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        }
        if (res.statusCode() == 404) {
            throw new IOException("No release of Jit has been published yet.");
        }
        if (res.statusCode() == 403 || res.statusCode() == 429) {
            throw new IOException("GitHub refused the request (rate limit, HTTP " + res.statusCode()
                    + "). Try again later.");
        }
        if (res.statusCode() != 200) {
            throw new IOException("GitHub answered HTTP " + res.statusCode());
        }
        return Release.fromJson(Json.parse(res.body()));
    }

    /** Downloads {@code asset} to {@code target}, reporting progress from 0 to 1 (or -1 when the size is unknown). */
    public static void download(Release.Asset asset, Path target, DoubleConsumer progress) throws IOException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(asset.url()))
                .header("Accept", "application/octet-stream")
                .header("User-Agent", userAgent())
                .GET().build();
        HttpResponse<InputStream> res;
        try {
            res = client().send(req, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        }
        if (res.statusCode() != 200) {
            res.body().close();
            throw new IOException("Download of " + asset.name() + " failed: HTTP " + res.statusCode());
        }
        long total = res.headers().firstValueAsLong("Content-Length").orElse(asset.size());
        Files.createDirectories(target.getParent());
        try (InputStream in = res.body(); OutputStream out = Files.newOutputStream(target)) {
            byte[] buf = new byte[64 * 1024];
            long done = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                progress.accept(total > 0 ? Math.min(1.0, done / (double) total) : -1);
                if (Thread.currentThread().isInterrupted()) {
                    throw new IOException("Download cancelled");
                }
            }
            if (total > 0 && done != total) {
                throw new IOException("Download of " + asset.name() + " is incomplete (" + done + " of " + total
                        + " bytes)");
            }
        }
    }
}
