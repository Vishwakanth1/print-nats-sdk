package com.magilhub.printnats.transport;

import org.junit.Test;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** maghilOrder QA #81: "Cover open" shown with the cover closed. */
public class ThermalStatusQueryTest {

    /** A fake ESC/POS printer: optional bytes sent on connect, then one answer per DLE EOT n (index n-1). */
    private static int fakePrinter(final byte[] onConnect, final int[] answers) throws Exception {
        final ServerSocket server = new ServerSocket(0);
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try (Socket s = server.accept()) {
                    OutputStream out = s.getOutputStream();
                    InputStream in = s.getInputStream();
                    if (onConnect.length > 0) {
                        out.write(onConnect);
                        out.flush();
                    }
                    byte[] cmd = new byte[3];
                    while (true) {
                        int read = 0;
                        while (read < 3) {
                            int r = in.read(cmd, read, 3 - read);
                            if (r < 0) return;
                            read += r;
                        }
                        out.write(answers[cmd[2] - 1]);
                        out.flush();
                    }
                } catch (Exception ignored) {
                    // test ends
                } finally {
                    try {
                        server.close();
                    } catch (Exception ignored) {
                        // closed
                    }
                }
            }
        });
        t.setDaemon(true);
        t.start();
        return server.getLocalPort();
    }

    @Test
    public void statusBytesAreRecognised() {
        assertTrue(ThermalStatusQuery.isStatusByte(0x12));
        assertTrue(ThermalStatusQuery.isStatusByte(0x16)); // DLE EOT 2 with cover open
        assertFalse(ThermalStatusQuery.isStatusByte(0x14)); // an ASB first byte
        assertFalse(ThermalStatusQuery.isStatusByte(0x00));
        assertFalse(ThermalStatusQuery.isStatusByte(0xFF));
    }

    @Test
    public void bytesWaitingOnConnectAreNotReadAsAnswers() throws Exception {
        // ASB: 4 status bytes pushed on connect (read in order, the 2nd one looks like "cover open"), cover now closed.
        int port = fakePrinter(new byte[]{0x14, 0x04, 0x00, 0x00}, new int[]{0x12, 0x12, 0x12, 0x12});
        Thread.sleep(100);
        ThermalPrinterStatus s = ThermalStatusQuery.query("127.0.0.1", port);
        assertFalse(s.unreachable);
        assertFalse("cover closed", s.coverOpen);
        assertFalse(s.hasBlocker());
    }

    @Test
    public void aRealCoverOpenIsStillReported() throws Exception {
        int port = fakePrinter(new byte[0], new int[]{0x12, 0x16, 0x12, 0x12});
        ThermalPrinterStatus s = ThermalStatusQuery.query("127.0.0.1", port);
        assertTrue(s.coverOpen);
        assertEquals("Cover open. Close the printer cover.", s.userMessage());
    }
}
