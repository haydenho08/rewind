package dev.lagless.server.net;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The built browser client (client/dist), so one server process hosts both the page and the
 * game: one deploy, one URL, and the WebSocket is same-origin (no CORS, no hard-coded host).
 *
 * <p>Security by construction: every file is read into memory ONCE at startup and looked up
 * by exact path. A request can only ever get one of those files, so path tricks like
 * {@code /../../etc/passwd} or {@code /%2e%2e/} have nothing to traverse: they're just keys
 * that aren't in the map. It also means serving never touches the disk, so it can't block a
 * Netty thread. (The client is ~50 KB; for a big site you'd use a CDN instead.)
 */
public final class StaticFiles {
    /** A file ready to send. */
    public record Asset(byte[] body, String contentType, String cacheControl) {}

    private static final int MAX_FILES = 200;
    private static final long MAX_TOTAL_BYTES = 20L * 1024 * 1024;

    private final Map<String, Asset> assets;

    private StaticFiles(Map<String, Asset> assets) {
        this.assets = Collections.unmodifiableMap(assets);
    }

    public static StaticFiles none() {
        return new StaticFiles(Map.of());
    }

    /** Loads every regular file under {@code root}; URL paths are "/" + the relative path. */
    public static StaticFiles load(Path root) {
        Map<String, Asset> out = new HashMap<>();
        long total = 0;
        try (Stream<Path> files = Files.walk(root)) {
            for (Path f : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                String rel = root.relativize(f).toString().replace('\\', '/');
                byte[] body = Files.readAllBytes(f);
                total += body.length;
                if (out.size() >= MAX_FILES || total > MAX_TOTAL_BYTES) {
                    throw new IllegalStateException("static dir too big: " + root);
                }
                out.put("/" + rel, new Asset(body, contentType(rel), cacheControl(rel)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("can't read static files from " + root, e);
        }
        if (!out.containsKey("/index.html")) throw new IllegalStateException("no index.html in " + root);
        return new StaticFiles(out);
    }

    public int size() {
        return assets.size();
    }

    /** The file for a request path ("/" means index.html), or null. Query strings are ignored. */
    public Asset get(String uri) {
        int q = uri.indexOf('?');
        String path = q >= 0 ? uri.substring(0, q) : uri;
        if (path.equals("/")) path = "/index.html";
        return assets.get(path);
    }

    static String contentType(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        if (p.endsWith(".html")) return "text/html; charset=utf-8";
        if (p.endsWith(".js")) return "text/javascript; charset=utf-8";
        if (p.endsWith(".css")) return "text/css; charset=utf-8";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".gif")) return "image/gif";
        if (p.endsWith(".ico")) return "image/x-icon";
        if (p.endsWith(".woff2")) return "font/woff2";
        return "application/octet-stream";
    }

    /**
     * Vite puts a content hash in every file name under assets/, so those can be cached
     * forever; index.html must always be revalidated so a new deploy is picked up.
     */
    static String cacheControl(String path) {
        return path.startsWith("assets/") ? "public, max-age=31536000, immutable" : "no-cache";
    }
}
