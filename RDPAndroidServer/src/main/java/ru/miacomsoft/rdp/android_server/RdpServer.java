package ru.miacomsoft.rdp.android_server;

import com.sun.net.httpserver.HttpServer;
import ru.miacomsoft.rdp.android_server.web.StaticHandler;
import ru.miacomsoft.rdp.android_server.ws.SignalingWsServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalTime;
import java.util.concurrent.Executors;

public final class RdpServer {

    private final ServerConfig cfg;
    private final DeviceRegistry registry = new DeviceRegistry();
    private final Path downloadDir;

    private HttpServer httpServer;
    private SignalingWsServer wsServer;

    public RdpServer(ServerConfig cfg) {
        this.cfg = cfg;
        this.downloadDir = Paths.get("downloads").toAbsolutePath().normalize();
        try { Files.createDirectories(this.downloadDir); } catch (IOException ignored) {}
    }

    public DeviceRegistry registry() {
        return registry;
    }

    public void start() throws IOException {
        StaticHandler staticHandler;
        try {
            staticHandler = new StaticHandler(cfg.staticDir);
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }

        httpServer = HttpServer.create(new InetSocketAddress(cfg.bind, cfg.httpPort), 50);
        httpServer.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "http-worker");
            t.setDaemon(true);
            return t;
        }));

        httpServer.createContext("/", staticHandler);

        httpServer.createContext("/api/devices", ex -> {
            String json = registry.snapshotDevices().toString();
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });

        // === Эндпоинт для загрузки файлов ===
        httpServer.createContext("/api/upload", ex -> {
            ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) { ex.sendResponseHeaders(204, -1); ex.close(); return; }
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { ex.sendResponseHeaders(405, -1); ex.close(); return; }

            String query = ex.getRequestURI().getQuery();
            String filename = "upload_" + System.currentTimeMillis() + ".bin";
            if (query != null && query.startsWith("name=")) {
                try { filename = URLDecoder.decode(query.substring(5), "UTF-8"); } catch (Exception ignored) {}
            }
            filename = filename.replaceAll("[\\\\/:*?\"<>|]", "_");
            Path dest = downloadDir.resolve(filename).normalize();

            try (InputStream in = ex.getRequestBody(); OutputStream out = Files.newOutputStream(dest)) {
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);

                // ИСПРАВЛЕНИЕ: Конвертируем в байты и берем длину массива байт, а не длину строки
                byte[] respBytes = ("OK: " + dest.getFileName().toString()).getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, respBytes.length);
                ex.getResponseBody().write(respBytes);
            } catch (Exception e) {
                byte[] err = ("Error: " + e.getMessage()).getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(500, err.length);
                ex.getResponseBody().write(err);
            } finally {
                ex.close();
            }
        });

        // === Эндпоинт для скачивания файлов ===
        httpServer.createContext("/api/download", ex -> {
            ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) { ex.sendResponseHeaders(204, -1); ex.close(); return; }

            String query = ex.getRequestURI().getQuery();
            String filename = null;
            if (query != null && query.startsWith("name=")) {
                try { filename = URLDecoder.decode(query.substring(5), "UTF-8"); } catch (Exception ignored) {}
            }
            if (filename == null || filename.contains("..")) { ex.sendResponseHeaders(400, -1); ex.close(); return; }

            Path file = downloadDir.resolve(filename).normalize();
            if (!file.startsWith(downloadDir) || !Files.isRegularFile(file)) {
                ex.sendResponseHeaders(404, -1); ex.close(); return;
            }

            ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + filename + "\"");
            ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
            ex.sendResponseHeaders(200, Files.size(file));
            try (OutputStream os = ex.getResponseBody(); InputStream is = Files.newInputStream(file)) {
                byte[] buf = new byte[8192]; int n;
                while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
            }
            ex.close();
        });

        httpServer.start();

        wsServer = new SignalingWsServer(
                new InetSocketAddress(cfg.bind, cfg.wsPort),
                registry,
                cfg.connectAckTimeoutMs,
                cfg.sessionIdleTimeoutMs);
        wsServer.setReuseAddr(true);
        wsServer.start();

        log("HTTP на " + cfg.bind + ":" + cfg.httpPort + ", WS на " + cfg.bind + ":" + cfg.wsPort);
        log("Статика: " + staticHandler.getBaseDir());
        log("Файлы: " + downloadDir);
    }

    public void stop() {
        if (wsServer != null) { try { wsServer.stop(1000); } catch (Exception ignored) {} wsServer = null; }
        if (httpServer != null) { httpServer.stop(0); httpServer = null; }
        log("Сервер остановлен");
    }

    public static void log(String msg) {
        System.out.println("[" + LocalTime.now() + "] [rdp] " + msg);
    }
}