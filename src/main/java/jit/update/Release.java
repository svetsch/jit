package jit.update;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** A GitHub release of Jit with its downloadable packages. */
public record Release(String tag, Version version, String name, String notes, String pageUrl, List<Asset> assets) {

    /** A file attached to a release. */
    public record Asset(String name, String url, long size) {
    }

    /** Reads a release object of the GitHub REST API ({@code GET /repos/{owner}/{repo}/releases/latest}). */
    @SuppressWarnings("unchecked")
    public static Release fromJson(Object json) {
        if (!(json instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException("Unexpected answer from GitHub");
        }
        String tag = str(m.get("tag_name"));
        List<Asset> assets = new ArrayList<>();
        if (m.get("assets") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> a && a.get("browser_download_url") != null) {
                    long size = a.get("size") instanceof Number n ? n.longValue() : -1;
                    assets.add(new Asset(str(a.get("name")), str(a.get("browser_download_url")), size));
                }
            }
        }
        String name = str(m.get("name"));
        return new Release(tag, Version.parse(tag), name.isBlank() ? tag : name, str(m.get("body")),
                str(m.get("html_url")), List.copyOf(assets));
    }

    private static String str(Object o) {
        return o == null ? "" : o.toString();
    }

    /** The first asset whose file name ends with {@code suffix} (case-insensitive), or {@code null}. */
    public Asset asset(String suffix) {
        String s = suffix.toLowerCase();
        for (Asset a : assets) {
            if (a.name().toLowerCase().endsWith(s)) {
                return a;
            }
        }
        return null;
    }
}
