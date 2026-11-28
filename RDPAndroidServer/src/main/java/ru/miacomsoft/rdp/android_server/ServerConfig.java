package ru.miacomsoft.rdp.android_server;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Конфигурация сервера, читаемая из JSON-файла.
 *
 * Особенности:
 *  - если файла нет — создаётся с дефолтным содержимым (см. {@link #DEFAULT_JSON});
 *  - в файле разрешены однострочные // и многострочные /* *\/ комментарии;
 *  - комментарии перед парсингом заменяются пробелами (длина и переводы строк
 *    сохраняются), поэтому позиции в JSONException совпадают с оригиналом;
 *  - при ошибке JSON выдаётся подробный отчёт: сообщение, строка/столбец,
 *    3 строки контекста до/после и указатель ^.
 */
public final class ServerConfig {

    public static final String DEF_BIND      = "0.0.0.0";
    public static final int    DEF_HTTP_PORT = 8080;
    public static final int    DEF_WS_PORT   = 8081;
    public static final String DEF_STATIC_DIR = "www";
    public static final long   DEF_CONNECT_ACK_TIMEOUT_MS   = 30_000L;
    public static final long   DEF_SESSION_IDLE_TIMEOUT_MS  = 30L * 60_000L;

    public String bind                = DEF_BIND;
    public int    httpPort            = DEF_HTTP_PORT;
    public int    wsPort              = DEF_WS_PORT;
    public String staticDir           = DEF_STATIC_DIR;
    public long   connectAckTimeoutMs = DEF_CONNECT_ACK_TIMEOUT_MS;
    public long   sessionIdleTimeoutMs= DEF_SESSION_IDLE_TIMEOUT_MS;

    private static final String DEFAULT_JSON = """
            // ============================================================
            // RDP Android Server — конфигурация.
            // Допустимы однострочные (//) и многострочные (/* */) комментарии.
            // После изменения файла перезапустите программу — значения
            // подхватятся автоматически.
            // ============================================================
            {
              // Адрес привязки: "0.0.0.0" — все интерфейсы, "127.0.0.1" — только локально
              "bind": "0.0.0.0",

              // HTTP-порт: статика (index.html, viewer.js) + REST (/api/devices, /api/config)
              "httpPort": 8080,

              // WebSocket-порт сигналинга (Android ↔ браузер)
              "wsPort": 8081,

              // Каталог со статикой. Относительный путь — от рабочей директории.
              // Пример: "www" или "C:/JavaProject/RDP/RDPAndroidServer/www"
              "staticDir": "www",

              // Сколько ждём conn_ack от Android (мс), прежде чем считать
              // подключение провалившимся по таймауту
              "connectAckTimeoutMs": 30000,

              // Сколько живёт простаивающая активная сессия (мс) до автозакрытия
              "sessionIdleTimeoutMs": 1800000
            }
            """;

    private ServerConfig() {}

    // ================================================================
    // Публичный API
    // ================================================================

    /**
     * Читает конфиг из файла. Если файла нет — создаёт с {@link #DEFAULT_JSON}.
     *
     * @throws ConfigException при синтаксической ошибке или недопустимых значениях;
     *                         сообщение уже отформатировано для печати в консоль
     */
    public static ServerConfig loadOrCreate(Path path) throws IOException, ConfigException {
        if (!Files.exists(path)) {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) {
                try { Files.createDirectories(parent); } catch (Exception ignored) {}
            }
            Files.writeString(path, DEFAULT_JSON, StandardCharsets.UTF_8);
            System.out.println("[config] Файл не найден — создан по умолчанию: "
                    + path.toAbsolutePath());
        }

        String raw = Files.readString(path, StandardCharsets.UTF_8);
        // Отрезаем UTF-8 BOM, если есть
        if (!raw.isEmpty() && raw.charAt(0) == '\uFEFF') raw = raw.substring(1);

        String stripped = stripComments(raw);

        JSONObject json;
        try {
            json = new JSONObject(stripped);
        } catch (JSONException e) {
            throw new ConfigException(buildErrorReport(raw, stripped, e), e);
        }

        ServerConfig cfg = new ServerConfig();
        cfg.bind                 = json.optString("bind", DEF_BIND);
        cfg.httpPort             = json.optInt("httpPort", DEF_HTTP_PORT);
        cfg.wsPort               = json.optInt("wsPort", DEF_WS_PORT);
        cfg.staticDir            = json.optString("staticDir", DEF_STATIC_DIR);
        cfg.connectAckTimeoutMs  = json.optLong("connectAckTimeoutMs", DEF_CONNECT_ACK_TIMEOUT_MS);
        cfg.sessionIdleTimeoutMs = json.optLong("sessionIdleTimeoutMs", DEF_SESSION_IDLE_TIMEOUT_MS);

        cfg.validate(path);
        return cfg;
    }

    private void validate(Path path) throws ConfigException {
        StringBuilder err = new StringBuilder();
        if (httpPort <= 0 || httpPort > 65535) {
            err.append("  • httpPort = ").append(httpPort)
                    .append(" — должен быть в диапазоне 1..65535\n");
        }
        if (wsPort <= 0 || wsPort > 65535) {
            err.append("  • wsPort = ").append(wsPort)
                    .append(" — должен быть в диапазоне 1..65535\n");
        }
        if (httpPort == wsPort && httpPort > 0) {
            err.append("  • httpPort и wsPort не должны совпадать (")
                    .append(httpPort).append(")\n");
        }
        if (staticDir == null || staticDir.isBlank()) {
            err.append("  • staticDir не задан\n");
        }
        if (connectAckTimeoutMs <= 0) {
            err.append("  • connectAckTimeoutMs должен быть > 0\n");
        }
        if (sessionIdleTimeoutMs <= 0) {
            err.append("  • sessionIdleTimeoutMs должен быть > 0\n");
        }
        if (err.length() > 0) {
            throw new ConfigException(
                    "[config] Некорректные значения в " + path.toAbsolutePath() + ":\n" + err);
        }
    }

    // ================================================================
    // Стриппер комментариев
    // ================================================================

    /**
     * Заменяет //- и /* *\/-комментарии пробелами (переводы строк сохраняются).
     *
     * Гарантии:
     *  - длина результата == длине исходной строки;
     *  - позиции непробельных символов не сдвигаются;
     *  - количество '\n' совпадает — номера строк будут точными;
     *  - строковые литералы ("...") не затрагиваются, escape-последовательности
     *    (\" и т.п.) учитываются.
     */
    static String stripComments(String src) {
        int n = src.length();
        StringBuilder out = new StringBuilder(n);
        int i = 0;
        boolean inString = false;

        while (i < n) {
            char c = src.charAt(i);

            if (inString) {
                out.append(c);
                if (c == '\\' && i + 1 < n) {
                    out.append(src.charAt(i + 1));  // копируем escape-пару как есть
                    i += 2;
                    continue;
                }
                if (c == '"') inString = false;
                i++;
                continue;
            }

            if (c == '"') {
                inString = true;
                out.append(c);
                i++;
                continue;
            }

            // // — однострочный
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                while (i < n && src.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
                continue;
            }

            // /* ... */ — многострочный
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                out.append("  ");
                i += 2;
                while (i < n) {
                    char ch = src.charAt(i);
                    if (ch == '*' && i + 1 < n && src.charAt(i + 1) == '/') {
                        out.append("  ");
                        i += 2;
                        break;
                    }
                    out.append(ch == '\n' ? '\n' : ' ');
                    i++;
                }
                continue;
            }

            out.append(c);
            i++;
        }
        return out.toString();
    }

    // ================================================================
    // Диагностика ошибок JSON
    // ================================================================

    private static final Pattern POS_LINE = Pattern.compile(
            "\\[character\\s+(\\d+)\\s+line\\s+(\\d+)\\]");
    private static final Pattern POS_ONLY = Pattern.compile("\\bat\\s+(\\d+)\\b");

    private static String buildErrorReport(String raw, String stripped, JSONException e) {
        String msg = e.getMessage() != null ? e.getMessage() : e.toString();

        int charPos = -1, lineNo = -1;
        Matcher m = POS_LINE.matcher(msg);
        if (m.find()) {
            try {
                charPos = Integer.parseInt(m.group(1));
                lineNo  = Integer.parseInt(m.group(2));
            } catch (NumberFormatException ignored) {}
        }
        if (charPos < 0) {
            Matcher m2 = POS_ONLY.matcher(msg);
            if (m2.find()) {
                try { charPos = Integer.parseInt(m2.group(1)); } catch (NumberFormatException ignored) {}
            }
        }
        if (charPos > 0 && lineNo < 0 && charPos <= stripped.length()) {
            lineNo = 1;
            for (int i = 0; i < charPos - 1; i++) {
                if (stripped.charAt(i) == '\n') lineNo++;
            }
        }

        StringBuilder sb = new StringBuilder(512);
        sb.append("[config] Ошибка разбора JSON.\n");
        sb.append("[config] Сообщение парсера: ").append(msg).append('\n');
        if (charPos > 0) {
            sb.append("[config] Позиция: символ ").append(charPos);
            if (lineNo > 0) sb.append(", строка ").append(lineNo);
            sb.append('\n');
        }

        if (lineNo > 0) {
            String[] lines = raw.split("\n", -1);
            int startIdx = Math.max(0, lineNo - 4);
            int endIdx   = Math.min(lines.length - 1, lineNo + 2);
            int numWidth = String.valueOf(endIdx + 1).length();

            // 1-based позиция начала строки lineNo в stripped/raw (считаем по '\n')
            int lineStartPos = 1;
            for (int k = 0; k < lineNo - 1 && k < lines.length; k++) {
                lineStartPos += lines[k].length() + 1;
            }
            int col = (charPos > 0) ? (charPos - lineStartPos + 1) : -1;

            sb.append("[config] Контекст (строки ").append(startIdx + 1)
                    .append("–").append(endIdx + 1).append("):\n");

            for (int idx = startIdx; idx <= endIdx; idx++) {
                String num = String.format("%" + numWidth + "d", idx + 1);
                sb.append("  ").append(num).append(" | ").append(lines[idx]).append('\n');
                if (idx + 1 == lineNo && col > 0) {
                    // Столбец 1-based → col-1 пробелов перед ^
                    sb.append("  ").append(" ".repeat(numWidth)).append(" | ")
                            .append(" ".repeat(Math.max(0, col - 1))).append("^\n");
                }
            }
        }
        return sb.toString();
    }

    // ================================================================
    // Исключение
    // ================================================================

    public static final class ConfigException extends Exception {
        public ConfigException(String message)                  { super(message); }
        public ConfigException(String message, Throwable cause) { super(message, cause); }
    }
}