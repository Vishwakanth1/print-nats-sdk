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
    public synchronized void startSaved() {
        if (config != null && instance == null) {
            com.magilhub.printnats.desktop.lan.DesktopLanServer.sync(dataDir, config.nats, sessionLocation(config), log);
            instance = build(config);
            applyEventDurables(instance);
            instance.start();
        }
    }

    public synchronized void configure(PrintNatsConfig c) throws IOException {
        this.config = c;
        save();
        if (instance != null) instance.stop();
        // LAN mode master: the shop's local nats-server runs here (before the SDK connects to it on 127.0.0.1).
        com.magilhub.printnats.desktop.lan.DesktopLanServer.sync(dataDir, c.nats, sessionLocation(c), log);
        instance = build(c);
        applyEventDurables(instance);
        instance.start();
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
    public synchronized PrintNatsConfig config() {
        return config;
    }

    public synchronized PrintNats sdk() {
        if (instance == null) throw new IllegalStateException("PrintNats not configured — call configure first");
        return instance;
    }

    public synchronized boolean isRunning() {
        return instance != null;
    }

    public synchronized void setRestaurant(JsonObject restaurant) throws IOException {
        requireConfig().restaurant = restaurant;
        save();
        if (instance != null) instance.setRestaurant(restaurant);
    }

    public synchronized void setPrinters(List<PrinterConfig> printers) throws IOException {
        requireConfig().printers = printers;
        save();
        if (instance != null) instance.setPrinters(printers);
    }

    public synchronized void setSession(Session session) throws IOException {
        requireConfig().session = session;
        save();
        if (instance != null) instance.setSession(session);
    }

    public synchronized void setDevices(JsonArray devices) throws IOException {
        PrintNatsConfig c = requireConfig();
        if (devices == null || devices.size() == 0) return;
        c.devices = devices;
        c.applyDevices();
        save();
        if (instance != null) instance.setDevices(devices, c.restaurant);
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
