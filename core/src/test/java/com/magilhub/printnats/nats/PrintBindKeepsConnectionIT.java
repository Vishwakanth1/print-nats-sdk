package com.magilhub.printnats.nats;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import io.nats.client.Connection;
import io.nats.client.JetStreamSubscription;
import io.nats.client.Nats;
import io.nats.client.PushSubscribeOptions;
import io.nats.client.api.AckPolicy;
import io.nats.client.api.ConsumerConfiguration;
import io.nats.client.api.StreamConfiguration;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** The print consumer held by another subscription must not take the host durables down with it. */
public class PrintBindKeepsConnectionIT {
    @Rule
    public NatsServerRule server = new NatsServerRule();

    private final BlockingQueue<String> connectionEvents = new LinkedBlockingQueue<>();
    private final BlockingQueue<DurableMessage> received = new LinkedBlockingQueue<>();
    private NatsClient client;
    private Connection holder;

    @After
    public void tearDown() throws Exception {
        if (client != null) client.stop();
        if (holder != null) holder.close();
    }

    private void awaitEvent(String type) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (type.equals(connectionEvents.poll(100, TimeUnit.MILLISECONDS))) return;
        }
        throw new AssertionError("no '" + type + "' connection event");
    }

    @Test
    public void hostDurableKeepsWorkingWhilePrintConsumerIsBoundElsewhere() throws Exception {
        holder = Nats.connect(server.url());
        holder.jetStreamManagement().addStream(StreamConfiguration.builder().name("PRINTKOT").subjects("printkot.>").build());
        holder.jetStreamManagement().addOrUpdateConsumer("PRINTKOT", ConsumerConfiguration.builder()
                .durable("D1").deliverSubject("D1").filterSubject("printkot.L1.D1").ackPolicy(AckPolicy.Explicit).build());
        JetStreamSubscription stale = holder.jetStream().subscribe(null, PushSubscribeOptions.bind("PRINTKOT", "D1"));
        holder.flush(Duration.ofSeconds(2));

        NatsConfig c = new NatsConfig();
        c.serverUrls = server.url();
        c.locationId = "L1";
        c.deviceId = "D1";
        c.testMode = false;
        c.initialBackoffMs = 200;
        c.maxBackoffMs = 400;
        c.reconnectWaitMs = 200;
        client = new NatsClient(c, new NatsEvents() {
            public void onPrintMessage(InboundMessage m) { }
            public void onStatusEvent(String s, byte[] d) { }
            public void onStatusHistoryEvent(String s, byte[] d) { }
            public void onConnectionEvent(String type, String detail) {
                connectionEvents.add(type);
            }
        }, null);
        client.start();
        awaitEvent("print_bind_failed");

        client.ensureStream("EVENTS", Arrays.asList("events.>"), 60_000);
        client.startDurable("EVENTS", "D1-event", "events.L1", new DurableHandler() {
            @Override
            public boolean onMessage(DurableMessage m) {
                received.add(m);
                return true;
            }
        });
        holder.jetStream().publish("events.L1", "UP_ORDER_REQUEST".getBytes(StandardCharsets.UTF_8));
        DurableMessage m = received.poll(5, TimeUnit.SECONDS);
        assertNotNull("event delivered while the print consumer is still bound elsewhere", m);
        assertFalse("connection kept", connectionEvents.contains("connect_failed"));

        stale.unsubscribe();
        holder.flush(Duration.ofSeconds(2));
        awaitEvent("subscribed");
        assertTrue(client.isConnected());
    }

    @Test
    public void recognisesTheAlreadyBoundError() {
        assertTrue(NatsClient.isAlreadyBound(new IllegalArgumentException("[SUB-90012] Consumer is already bound to a subscription.")));
        assertFalse(NatsClient.isAlreadyBound(new IllegalArgumentException("[SUB-90011] Consumer not found, required in bind mode.")));
        assertFalse(NatsClient.isAlreadyBound(null));
    }
}
