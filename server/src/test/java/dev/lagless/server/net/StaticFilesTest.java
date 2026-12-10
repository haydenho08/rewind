package dev.lagless.server.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StaticFilesTest {
    @TempDir
    Path dist;

    private StaticFiles build() throws Exception {
        Files.writeString(dist.resolve("index.html"), "<h1>LagLess</h1>");
        Files.createDirectories(dist.resolve("assets"));
        Files.writeString(dist.resolve("assets/index-abc123.js"), "console.log(1)");
        // A secret next to (not inside) the static root must never be reachable.
        Files.writeString(dist.getParent().resolve("secret-" + dist.getFileName() + ".txt"), "nope");
        return StaticFiles.load(dist);
    }

    @Test
    void servesIndexForRootAndAssetsByExactPath() throws Exception {
        StaticFiles f = build();
        assertArrayEquals("<h1>LagLess</h1>".getBytes(StandardCharsets.UTF_8), f.get("/").body());
        assertEquals("text/html; charset=utf-8", f.get("/index.html").contentType());
        assertEquals("no-cache", f.get("/?room=3").cacheControl(), "query ignored; index always revalidated");
        StaticFiles.Asset js = f.get("/assets/index-abc123.js");
        assertEquals("text/javascript; charset=utf-8", js.contentType());
        assertEquals("public, max-age=31536000, immutable", js.cacheControl(), "hashed names cache forever");
    }

    @Test
    void pathTricksFindNothing() throws Exception {
        StaticFiles f = build();
        String secret = "secret-" + dist.getFileName() + ".txt";
        for (String evil : new String[] {"/../" + secret, "/assets/../../" + secret, "/%2e%2e/" + secret,
                "/..\\" + secret, "//index.html", "/index.html/", "/assets", "/assets/", "index.html", ""}) {
            assertNull(f.get(evil), evil);
        }
    }

    @Test
    void refusesADirectoryWithoutIndex() throws Exception {
        Files.writeString(dist.resolve("other.html"), "x");
        assertThrows(IllegalStateException.class, () -> StaticFiles.load(dist));
    }
}
