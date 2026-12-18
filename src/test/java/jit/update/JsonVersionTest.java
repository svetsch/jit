package jit.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class JsonVersionTest {

    @Test
    void parsesJson() {
        Object v = Json.parse(" {\"a\": [1, 2.5, -3e2, true, false, null], \"s\": \"x\\\"y\\n\\u00e9\\/\", \"o\": {}} ");
        Map<?, ?> m = (Map<?, ?>) v;
        assertEquals(List.of(1.0, 2.5, -300.0, true, false), ((List<?>) m.get("a")).subList(0, 5));
        assertNull(((List<?>) m.get("a")).get(5));
        assertEquals("x\"y\n\u00e9/", m.get("s"));
        assertEquals(Map.of(), m.get("o"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("{\"a\": }"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("[1] x"));
    }

    @Test
    void comparesVersions() {
        assertTrue(Version.parse("v1.0.3").compareTo(Version.parse("1.0.2")) > 0);
        assertTrue(Version.parse("1.0.10").compareTo(Version.parse("1.0.9")) > 0);
        assertTrue(Version.parse("1.0.2").compareTo(Version.parse("1.0.2-SNAPSHOT")) > 0);
        assertTrue(Version.parse("1.1").compareTo(Version.parse("1.0.5")) > 0);
        assertEquals(0, Version.parse("1.2").compareTo(Version.parse("1.2.0")));
        assertNull(Version.parse("development"));
        assertEquals("1.2.3-rc1", Version.parse("v1.2.3-rc1").toString());
    }

    @Test
    void readsRelease() {
        String json = """
                {"tag_name":"v1.0.3","name":"","body":"Fixes","html_url":"https://github.com/svetsch/jit/releases/tag/v1.0.3",
                 "assets":[
                  {"name":"Jit-1.0.3-linux-x64.tar.gz","size":123,"browser_download_url":"https://example.invalid/l"},
                  {"name":"Jit-1.0.3-windows-x64.zip","size":456,"browser_download_url":"https://example.invalid/w"},
                  {"name":"Jit-1.0.3-windows-x64.msi","size":789,"browser_download_url":"https://example.invalid/m"}]}
                """;
        Release r = Release.fromJson(Json.parse(json));
        assertEquals("v1.0.3", r.name());
        assertEquals(Version.parse("1.0.3"), r.version());
        assertEquals(456, r.asset("-windows-x64.zip").size());
        assertNull(r.asset("-macos-arm64.zip"));
    }
}
