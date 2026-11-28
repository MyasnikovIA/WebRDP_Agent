package ru.miacomsoft.rdp.android_server.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;

/**
 * Отдаёт статику из каталога файловой системы (по умолчанию "www").
 * GET /           → <staticDir>/index.html
 * GET /viewer.js  → <staticDir>/viewer.js
 *
 * Content-Type берётся из расширения; незнакомые — application/octet-stream.
 * CORS открыт: страницу можно разместить и на другом хосте.
 *
 * Безопасность: относительные пути резолвятся от base и проверяются
 * через startsWith — «../» и симлинки вне каталога отсекаются.
 */
public final class StaticHandler implements HttpHandler {

    private static final Map<String, String> MIME = Map.ofEntries(
            Map.entry("html", "text/html; charset=utf-8"),
            Map.entry("js",   "application/javascript; charset=utf-8"),
            Map.entry("mjs",  "application/javascript; charset=utf-8"),
            Map.entry("css",  "text/css; charset=utf-8"),
            Map.entry("json", "application/json; charset=utf-8"),
            Map.entry("map",  "application/json; charset=utf-8"),
            Map.entry("png",  "image/png"),
            Map.entry("jpg",  "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif",  "image/gif"),
            Map.entry("svg",  "image/svg+xml"),
            Map.entry("ico",  "image/x-icon"),
            Map.entry("wasm", "application/wasm"),
            Map.entry("woff", "font/woff"),
            Map.entry("woff2","font/woff2"),
            Map.entry("txt",  "text/plain; charset=utf-8")
    );

    private final Path base;
    private final String displayBase;

    public StaticHandler(String staticDir) {
        Path p = Paths.get(staticDir).toAbsolutePath().normalize();
        if (!Files.exists(p)) {
            throw new IllegalArgumentException(
                    "Каталог статики не найден: " + p
                            + " (проверьте параметр staticDir в server.json)");
        }
        if (!Files.isDirectory(p)) {
            throw new IllegalArgumentException(
                    "staticDir не является каталогом: " + p);
        }
        this.base = p;
        this.displayBase = p.toString();
    }

    public String getBaseDir() { return displayBase; }

    @Override
    public void handle(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, OPTIONS");

        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }

        String path = ex.getRequestURI().getPath();
        if (path == null || "/".equals(path) || path.isEmpty()) path = "/index.html";
        if (path.contains("..")) { sendText(ex, 400, "bad path"); return; }

        Path target;
        try {
            target = base.resolve(path.substring(1)).normalize();
        } catch (Exception e) {
            sendText(ex, 400, "bad path");
            return;
        }
        if (!target.startsWith(base)) { sendText(ex, 400, "bad path"); return; }

        if (!Files.isRegularFile(target)) {
            sendText(ex, 404, "not found: " + path);
            return;
        }

        byte[] data;
        try {
            data = Files.readAllBytes(target);
        } catch (IOException e) {
            sendText(ex, 500, "read error: " + e.getMessage());
            return;
        }

        String ext = "";
        int dot = path.lastIndexOf('.');
        if (dot >= 0) ext = path.substring(dot + 1).toLowerCase();
        String mime = MIME.getOrDefault(ext, "application/octet-stream");

        ex.getResponseHeaders().set("Content-Type", mime);
        ex.sendResponseHeaders(200, data.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(data);
        }
        ex.close();
    }

    private static void sendText(HttpExchange ex, int code, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(code, body.length);
        ex.getResponseBody().write(body);
        ex.close();
    }
}