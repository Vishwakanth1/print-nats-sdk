package com.magilhub.printnats.desktop;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.magilhub.printnats.PrintNats;
import com.magilhub.printnats.PrintNatsConfig;
import com.magilhub.printnats.queue.PrinterConfig;
import com.magilhub.printnats.rules.Session;
import com.magilhub.printnats.transport.RoutingTransport;
import com.magilhub.printnats.transport.TcpPrinterTransport;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Desktop counterpart of PrintNatsAndroid: one SDK instance built with desktop pieces, config persisted in
 * {@code <dataDir>/config.json} so the sidecar (started by Electron/NW.js or as a Windows service) resumes
 * printing without the UI.
 */
public final class DesktopHost {
    private final File dataDir;
    private final FileLogSink log;
    private PrintNats instance;
    private PrintNatsConfig config;
    private PrintNats.Listener listener;

    public DesktopHost(File dataDir) {
        this.dataDir = dataDir;
        dataDir.mkdirs();
        this.log = new FileLogSink(new File(dataDir, "logs"));
        log.prune(3);
        String json = FileStores.read(configFile());
        this.config = json == null ? null : PrintNatsConfig.fromJson(json);
    }

    public FileLogSink log() {
        return log;
    }

    // ---- host state kept across SDK rebuilds (Android parity: PrintNatsAndroid.applyHostState) ----------------------
    //
    // configure() builds a NEW PrintNats instance. The page's durable consumer (the tablet-sync stream, OFFSYNC), its
    // streams and its app subjects lived only in the old instance, so after a reconfigure the desktop stopped
    // receiving the other devices' changes unless the page happened to re-register them in time — a table checked out
    // on a tablet stayed occupied on the desktop with no internet (online, the cloud pull hid it). Android keeps the
    // same registry and re-applies it on every rebuild; this is the desktop copy.

    private static final class DurableSpec {
        final String stream;
        final String filterSubject;
        final boolean deliverNew;
        final com.magilhub.printnats.nats.DurableHandler handler;

        DurableSpec(String stream, String filterSubject, boolean deliverNew,
                    com.magilhub.printnats.nats.DurableHandler handler) {
            this.stream = stream;
            this.filterSubject = filterSubject;
            this.deliverNew = deliverNew;
            this.handler = handler;
        }
    }

    private final java.util.Set<String> appSubjects = new java.util.LinkedHashSet<>();
    /** name → {subjects, maxAgeMs}. */
    private final java.util.Map<String, Object[]> streams = new java.util.LinkedHashMap<>();
    private final java.util.Map<String, DurableSpec> durables = new java.util.LinkedHashMap<>();

    /** New instance, not started yet: only registers — bound / applied on its first connect. Call under the lock. */
    private void applyHostState(PrintNats s) {
        for (String subject : appSubjects) s.subscribeApp(subject);
        for (java.util.Map.Entry<String, Object[]> e : streams.entrySet()) {
            try {
                @SuppressWarnings("unchecked")
                List<String> subjects = (List<String>) e.getValue()[0];
                s.ensureStream(e.getKey(), subjects, (Long) e.getValue()[1]);
            } catch (Exception notConnectedYet) {
                // remembered by the client; applied on connect
            }
        }
        for (java.util.Map.Entry<String, DurableSpec> e : durables.entrySet()) {
            try {
                DurableSpec d = e.getValue();
                s.startDurable(d.stream, e.getKey(), d.filterSubject, d.deliverNew, d.handler);
            } catch (Exception ignored) {
                // registered; bound on connect
            }
        }
        if (!durables.isEmpty()) log.append("nats_", "Re-registered " + durables.size() + " durable(s) on the new SDK instance");
    }

    /** See {@link PrintNats#ensureStream}; remembered for rebuilt instances. Throws when not connected. */
    public void ensureStream(String name, List<String> subjects, long maxAgeMs) throws Exception {
        synchronized (this) {
            streams.put(name, new Object[]{new java.util.ArrayList<>(subjects), maxAgeMs});
        }
        sdk().ensureStream(name, subjects, maxAgeMs); // network: outside the host lock
    }

    /** See {@link PrintNats#startDurable}; kept across SDK rebuilds (configure). */
    public void startDurable(String stream, String durable, String filterSubject, boolean deliverNew,
                             com.magilhub.printnats.nats.DurableHandler handler) throws Exception {
        synchronized (this) {
            durables.put(durable, new DurableSpec(stream, filterSubject, deliverNew, handler));
        }
        sdk().startDurable(stream, durable, filterSubject, deliverNew, handler);
    }

    public void stopDurable(String durable) {
        PrintNats s;
        synchronized (this) {
            durables.remove(durable);
            s = instance;
        }
        if (s != null) s.stopDurable(durable);
    }

    /** Delete on the server and forget it locally (so a rebuild doesn't re-create it). */
    public boolean deleteConsumer(String stream, String durable) throws Exception {
        synchronized (this) {
            DurableSpec d = durables.get(durable);
            if (d != null && d.stream.equals(stream)) durables.remove(durable);
        }
        return sdk().deleteConsumer(stream, durable);
    }

    public void subscribeApp(String subject) {
        synchronized (this) {
            appSubjects.add(subject);
        }
        sdk().subscribeApp(subject);
    }

    public void unsubscribeApp(String subject) {
        synchronized (this) {
            appSubjects.remove(subject);
        }
        sdk().unsubscribeApp(subject);
    }

    private com.magilhub.printnats.pipeline.RelayOrderHook relayOrderHook;

    /** Master: host hook for relayed orders (the page's onRelayOrder through LocalServer). Applied now and on rebuild. */
    public synchronized void setRelayOrderHook(com.magilhub.printnats.pipeline.RelayOrderHook hook) {
        this.relayOrderHook = hook;
        if (instance != null) instance.setRelayOrderHook(hook);
    }

    public synchronized void setListener(PrintNats.Listener l) {
        this.listener = l;
    }

    /** Start from the saved config (if any). */
    /** Longest a UI request waits for {@link #startSavedAsync} before it proceeds anyway. */
    private static final long STARTUP_WAIT_MS = 45000;
    /** Non-null once {@link #startSavedAsync} ran; released when the saved start finished (or failed). */
    private volatile CountDownLatch startup;

    /**
     * {@link #startSaved} on a background thread. The sidecar reports READY right after its local HTTP server listens,
     * so the shell never times out on the slow part (queue recovery, the LAN nats-server, NATS clients); a UI request
     * that needs the SDK meanwhile waits for it here ({@link #awaitStartup}) instead of failing "not configured".
     */
    public void startSavedAsync() {
        final CountDownLatch done = new CountDownLatch(1);
        startup = done;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                long t0 = System.currentTimeMillis();
                try {
                    startSaved();
                    log.append("nats_", "Saved config started in " + (System.currentTimeMillis() - t0) + " ms");
                } catch (Throwable e) {
                    log.append("nats_", "Saved config start failed: " + e);
                } finally {
                    done.countDown();
                }
            }
        }, "print-nats-startup");
        t.setDaemon(true);
        t.start();
    }

    private void awaitStartup() {
        CountDownLatch l = startup;
        if (l == null || l.getCount() == 0) return;
        try {
            if (!l.await(STARTUP_WAIT_MS, TimeUnit.MILLISECONDS)) {
                log.append("nats_", "Saved config still starting after " + STARTUP_WAIT_MS + " ms — request proceeds");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public synchronized void startSaved() {
        if (config != null && instance == null) {
            com.magilhub.printnats.desktop.lan.DesktopLanServer.sync(dataDir, config.nats, sessionLocation(config), log);
            instance = build(config);
            applyHostState(instance);
            applyEventDurables(instance);
            instance.start();
        }
    }

    public void configure(PrintNatsConfig c) throws IOException {
        awaitStartup();
        synchronized (this) {
            this.config = c;
            save();
            if (instance != null) instance.stop();
            // LAN mode master: the shop's local nats-server runs here (before the SDK connects to it on 127.0.0.1).
            com.magilhub.printnats.desktop.lan.DesktopLanServer.sync(dataDir, c.nats, sessionLocation(c), log);
            instance = build(c);
            applyHostState(instance);
            applyEventDurables(instance);
            instance.start();
        }
    }

    private static final class EventDurableSpec {
        final String filterSubject;
        final com.magilhub.printnats.nats.DurableOptions options;
        final com.magilhub.printnats.nats.DurableHandler handler;

        EventDurableSpec(String filterSubject, com.magilhub.printnats.nats.DurableOptions options,
                         com.magilhub.printnats.nats.DurableHandler handler) {
            this.filterSubject = filterSubject;
            this.options = options;
            this.handler = handler;
        }
    }

    private final java.util.Map<String, EventDurableSpec> eventDurables = new java.util.LinkedHashMap<>();

    /** See {@link PrintNats#startEventDurable}; kept across SDK rebuilds (configure / restart). */
    public void startEventDurable(String durable, String filterSubject,
                                  com.magilhub.printnats.nats.DurableOptions options,
                                  com.magilhub.printnats.nats.DurableHandler handler) throws Exception {
        PrintNats s;
        synchronized (this) {
            eventDurables.put(durable, new EventDurableSpec(filterSubject, options, handler));
            s = instance;
        }
        if (s == null) throw new IllegalStateException("PrintNats not configured — call configure first");
        s.startEventDurable(durable, filterSubject, options, handler);
    }

    public void stopEventDurable(String durable) {
        PrintNats s;
        synchronized (this) {
            eventDurables.remove(durable);
            s = instance;
        }
        if (s != null) s.stopEventDurable(durable);
    }

    private void applyEventDurables(PrintNats s) {
        for (java.util.Map.Entry<String, EventDurableSpec> e : eventDurables.entrySet()) {
            try {
                EventDurableSpec d = e.getValue();
                s.startEventDurable(e.getKey(), d.filterSubject, d.options, d.handler);
            } catch (Exception ignored) {
            }
        }
    }

    public synchronized void stop() {
        if (instance != null) instance.stop();
        instance = null;
        com.magilhub.printnats.desktop.lan.DesktopLanServer.stop();
    }

    /** The saved config (LAN status), or null before the first configure. */
    public PrintNatsConfig config() {
        awaitStartup();
        synchronized (this) {
            return config;
        }
    }

    public PrintNats sdk() {
        awaitStartup();
        synchronized (this) {
            if (instance == null) throw new IllegalStateException("PrintNats not configured — call configure first");
            return instance;
        }
    }

    public boolean isRunning() {
        awaitStartup();
        synchronized (this) {
            return instance != null;
        }
    }

    public void setRestaurant(JsonObject restaurant) throws IOException {
        awaitStartup();
        synchronized (this) {
            requireConfig().restaurant = restaurant;
            save();
            if (instance != null) instance.setRestaurant(restaurant);
        }
    }

    public void setPrinters(List<PrinterConfig> printers) throws IOException {
        awaitStartup();
        synchronized (this) {
            requireConfig().printers = printers;
            save();
            if (instance != null) instance.setPrinters(printers);
        }
    }

    public void setSession(Session session) throws IOException {
        awaitStartup();
        synchronized (this) {
            requireConfig().session = session;
            save();
            if (instance != null) instance.setSession(session);
        }
    }

    public void setDevices(JsonArray devices) throws IOException {
        awaitStartup();
        synchronized (this) {
            PrintNatsConfig c = requireConfig();
            if (devices == null || devices.size() == 0) return;
            c.devices = devices;
            c.applyDevices();
            save();
            if (instance != null) instance.setDevices(devices, c.restaurant);
        }
    }

    private static String sessionLocation(PrintNatsConfig c) {
        return c != null && c.session != null ? c.session.locationId : null;
    }

    private PrintNatsConfig requireConfig() {
        if (config == null) throw new IllegalStateException("PrintNats not configured — call configure first");
        return config;
    }

    private void save() throws IOException {
        FileStores.atomicWrite(configFile(), config.toJson());
    }

    private File configFile() {
        return new File(dataDir, "config.json");
    }

    private PrintNats build(PrintNatsConfig c) {
        WindowsQueueTransport spooler = new WindowsQueueTransport();
        RoutingTransport transport = new RoutingTransport(log)
                .register(PrinterConfig.Connection.WINDOWS_QUEUE, spooler)
                .register(PrinterConfig.Connection.USB, spooler)       // desktop USB printers = spooler printers
                .registerStar(PrinterConfig.Connection.LAN, new TcpPrinterTransport())
                .registerStar(PrinterConfig.Connection.WINDOWS_QUEUE, spooler)
                .registerStar(PrinterConfig.Connection.USB, spooler);
        return c.toBuilder()
                .jobStore(new FileStores.Jobs(new File(dataDir, "jobs.json")))
                .inboundStore(new FileStores.Inbound(new File(dataDir, "inbound.json")))
                .outboxStore(new FileStores.Outbox(new File(dataDir, "outbox.json")))
                // LAN master: print status forwarded to the cloud is buffered here while the internet is out
                .cloudOutboxStore(new FileStores.Outbox(new File(dataDir, "outbox-cloud.json")))
                .transport(transport)
                .starEncoder(new com.magilhub.printnats.render.StarDotImpactEncoder())
                .receiptRenderer(new com.magilhub.printnats.desktop.render.Java2dReceiptRenderer())
                // Template 6 prints as a bitmap (MerchantApp image mode); every other template is text.
                .kotBitmapRenderer(new com.magilhub.printnats.desktop.render.T6KotBitmapRenderer())
                .log(log)
                .listener(listener)
                .relayOrderHook(relayOrderHook)
                .dataCapDevice(false)
                .onPrinterAddressChanged((ids, oldAddress, newAddress) -> persistQuietly()) // c.ipOverrides is live
                .build();
    }

    private synchronized void persistQuietly() {
        try {
            if (config != null) save();
        } catch (IOException e) {
            log.append("print_", "IP-RESCAN:: could not save config: " + e);
        }
    }
}
