package ru.miacomsoft.rdp.android_server;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.CountDownLatch;

/**
 * Точка входа сигнального сервера.
 *
 * <pre>
 *   java -jar RDPAndroidServer.jar
 *   java -jar RDPAndroidServer.jar --config /etc/rdp/server.json
 *   java -jar RDPAndroidServer.jar --http-port 9090 --ws-port 9091
 * </pre>
 *
 * Параметры берутся из JSON-конфига (по умолчанию server.json рядом
 * с рабочей директорией); CLI-флаги --http-port/--ws-port/--bind
 * переопределяют значения из файла на один запуск.
 */
public class Main {

    public static void main(String[] args) throws Exception {
        Path configPath = Paths.get("server.json");

        // Предварительный проход: только --config и --help
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if ("-c".equals(a) || "--config".equals(a)) {
                if (i + 1 >= args.length) {
                    System.err.println("[config] --config требует путь к файлу");
                    System.exit(1);
                }
                configPath = Paths.get(args[++i]);
            } else if ("--help".equals(a)) {
                printHelp();
                return;
            }
        }

        ServerConfig cfg;
        try {
            cfg = ServerConfig.loadOrCreate(configPath);
        } catch (ServerConfig.ConfigException e) {
            System.err.println(e.getMessage());
            System.err.println("[config] Исправьте ошибку в "
                    + configPath.toAbsolutePath() + " и перезапустите сервер.");
            System.exit(2);
            return;
        } catch (IOException e) {
            System.err.println("[config] Не удалось прочитать "
                    + configPath.toAbsolutePath() + ": " + e.getMessage());
            System.exit(2);
            return;
        }

        // Основной проход: CLI-overrides поверх конфига (кроме уже обработанного --config)
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "-c", "--config" -> i++;   // уже обработано выше
                case "-h", "--http-port" -> {
                    if (i + 1 >= args.length) fail("--http-port требует значение");
                    cfg.httpPort = parseIntSafe(args[++i], "--http-port");
                }
                case "-w", "--ws-port" -> {
                    if (i + 1 >= args.length) fail("--ws-port требует значение");
                    cfg.wsPort = parseIntSafe(args[++i], "--ws-port");
                }
                case "-b", "--bind" -> {
                    if (i + 1 >= args.length) fail("--bind требует значение");
                    cfg.bind = args[++i];
                }
                default -> {
                    System.err.println("Неизвестный аргумент: " + a);
                    printHelp();
                    System.exit(1);
                }
            }
        }

        if (cfg.httpPort == cfg.wsPort) {
            fail("httpPort и wsPort не должны совпадать: " + cfg.httpPort);
        }

        RdpServer server = new RdpServer(cfg);
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "rdp-shutdown"));
        try {
            server.start();
        } catch (IOException e) {
            System.err.println("[rdp] Не удалось запустить сервер: " + e.getMessage());
            System.exit(3);
            return;
        }

        System.out.println("[rdp] HTTP " + cfg.bind + ":" + cfg.httpPort
                + ", WS " + cfg.bind + ":" + cfg.wsPort);
        System.out.println("[rdp] Конфиг: " + configPath.toAbsolutePath());
        System.out.println("[rdp] Статика: " + cfg.staticDir);
        System.out.println("[rdp] Откройте в браузере: http://"
                + (cfg.bind.equals("0.0.0.0") ? "<host>" : cfg.bind)
                + ":" + cfg.httpPort + "/");

        new CountDownLatch(1).await();
    }

    private static int parseIntSafe(String s, String opt) {
        try { return Integer.parseInt(s.trim()); }
        catch (NumberFormatException e) { fail("Некорректное число для " + opt + ": " + s); return 0; }
    }

    private static void fail(String msg) {
        System.err.println(msg);
        System.exit(1);
    }

    private static void printHelp() {
        System.out.println("""
                RDP Android Server

                Использование:
                  java -jar RDPAndroidServer.jar [опции]

                Опции (переопределяют значения из конфига на один запуск):
                  -c, --config    <path>   Путь к JSON-конфигу (по умолчанию server.json)
                  -h, --http-port <int>    HTTP-порт (по умолчанию из конфига)
                  -w, --ws-port   <int>    WS-порт   (по умолчанию из конфига)
                  -b, --bind      <addr>   Адрес привязки (по умолчанию из конфига)
                  --help                   Справка

                Конфиг (server.json) создаётся автоматически при первом запуске.
                Допустимы // и /* */ комментарии; при синтаксической ошибке
                выводится контекст с указанием строки и столбца.
                """);
    }
}