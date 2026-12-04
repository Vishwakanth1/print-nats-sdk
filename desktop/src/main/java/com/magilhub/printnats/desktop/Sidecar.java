package com.magilhub.printnats.desktop;

import java.io.File;
import java.security.SecureRandom;

/**
 * Desktop entry point. Launched by Electron (Windows 10/11) or NW.js 0.14.7 (Windows XP) with a bundled JRE, or
 * as a Windows service (WinSW) so printing continues with the UI closed.
 *
 * <pre>java -jar print-nats-desktop.jar [--port 0] [--token &lt;secret&gt;] [--data-dir &lt;dir&gt;]</pre>
 * Prints {@code READY port=<n>} on stdout once listening, and writes {@code <dataDir>/endpoint.json}
 * ({@code {"port":n,"token":"…"}}) so a UI started later (service mode) can find it.
 */
public final class Sidecar {
    private Sidecar() {
    }

    public static void main(String[] args) throws Exception {
        int port = 0;
        String token = null;
        File dataDir = defaultDataDir();
        boolean exitWithParent = false;
        for (int i = 0; i + 1 < args.length; i += 2) {
            if ("--port".equals(args[i])) port = Integer.parseInt(args[i + 1]);
            else if ("--token".equals(args[i])) token = args[i + 1];
            else if ("--data-dir".equals(args[i])) dataDir = new File(args[i + 1]);
            else if ("--nats-server".equals(args[i])) com.magilhub.printnats.desktop.lan.DesktopLanServer.setBinary(args[i + 1]);
            else if ("--exit-with-parent".equals(args[i])) exitWithParent = "true".equals(args[i + 1]);
        }
        if (exitWithParent) watchParent();
        if (token == null || token.isEmpty()) token = randomToken();

        final DesktopHost host = new DesktopHost(dataDir);
        final LocalServer server = new LocalServer(host, port, token);
        server.start();
        // READY as soon as the local HTTP server listens; the saved config (queue recovery, LAN nats-server, NATS
        // clients) starts in the background — requests that need it wait for it (DesktopHost.awaitStartup). Before,
        // READY came only after all of that and a slow start made the shell give up ("did not report READY").
        host.startSavedAsync();
        FileStores.atomicWrite(new File(dataDir, "endpoint.json"),
                "{\"port\":" + server.port() + ",\"token\":\"" + token + "\"}");
        host.log().append("nats_", "Sidecar READY port=" + server.port() + " dataDir=" + dataDir
                + " pid=" + pid());
        System.out.println("READY port=" + server.port());
        System.out.flush();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop();
            host.stop();
        }, "sidecar-shutdown"));
        Thread.currentThread().join(); // run until killed
    }

    /**
     * {@code --exit-with-parent true} (Electron): the shell keeps our stdin open; when the shell dies — killed in Task
     * Manager, crashed, Windows restarted — stdin hits EOF and we exit, which runs the shutdown hook and stops the LAN
     * nats-server too. Without this they kept running orphaned, holding the data dir and port 4222, and the next app
     * start never saw READY. Not used in Windows-service mode (no stdin there).
     */
    private static void watchParent() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] buf = new byte[256];
                    while (System.in.read(buf) >= 0) {
                        // the shell never writes; just wait for EOF
                    }
                } catch (Exception ignored) {
                    // pipe broken — same as EOF
                }
                System.exit(0);
            }
        }, "sidecar-parent-watch");
        t.setDaemon(true);
        t.start();
    }

    /** This JVM's process id (Java 8 compatible), or "?" — logged so a stray sidecar can be matched to its log. */
    static String pid() {
        String name = java.lang.management.ManagementFactory.getRuntimeMXBean().getName();
        int at = name.indexOf('@');
        return at > 0 ? name.substring(0, at) : "?";
    }

    static File defaultDataDir() {
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isEmpty()) return new File(appData, "PrintNats");
        return new File(System.getProperty("user.home"), ".print-nats");
    }

    static String randomToken() {
        byte[] b = new byte[24];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
