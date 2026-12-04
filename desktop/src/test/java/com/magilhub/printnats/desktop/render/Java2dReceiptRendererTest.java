package com.magilhub.printnats.desktop.render;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.magilhub.printnats.desktop.render.compat.Bitmap;
import com.magilhub.printnats.desktop.render.compat.Context;
import com.magilhub.printnats.desktop.render.legacy.framework.ConnectionUtils.PrintUtil;
import com.magilhub.printnats.desktop.render.legacy.framework.async.AsyncEscPosPrinter;
import com.magilhub.printnats.desktop.render.legacy.framework.pojo.ReceiptPojo.ReceiptPojo;
import com.magilhub.printnats.queue.JobKind;
import com.magilhub.printnats.queue.PrintJob;
import com.magilhub.printnats.queue.PrinterConfig;
import com.magilhub.printnats.render.RenderResult;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;

import javax.imageio.ImageIO;

public class Java2dReceiptRendererTest {
    static {
        System.setProperty("java.awt.headless", "true");
    }

    private static final File PREVIEWS = new File(System.getProperty("user.dir"), "build/receipt-previews");
    private static final Java2dReceiptRenderer RENDERER = new Java2dReceiptRenderer();

    @BeforeClass
    public static void setUp() {
        assertTrue(PREVIEWS.isDirectory() || PREVIEWS.mkdirs());
        System.out.println("receipt previews: " + PREVIEWS.getAbsolutePath());
    }

    // ---- image receipts ----------------------------------------------------------------------------------------

    @Test
    public void fullImageReceipt58() throws Exception {
        imageReceipt("receipt-full", ReceiptFixtures.fullReceipt(), true);
    }

    @Test
    public void fullImageReceipt80() throws Exception {
        imageReceipt("receipt-full", ReceiptFixtures.fullReceipt(), false);
    }

    @Test
    public void tipSuggestionReceipt58And80() throws Exception {
        imageReceipt("receipt-eod-tip", ReceiptFixtures.tipReceipt(), true);
        imageReceipt("receipt-eod-tip", ReceiptFixtures.tipReceipt(), false);
    }

    @Test
    public void splitTransactionReceipt58And80() throws Exception {
        imageReceipt("receipt-split-txn", ReceiptFixtures.splitTransactionReceipt(), true);
        imageReceipt("receipt-split-txn", ReceiptFixtures.splitTransactionReceipt(), false);
    }

    /** Image receipt stream = LF, GS v 0 (432 / 576 dots), GS V 1 — PrintUtil.printReceiptFromJson. */
    @Test
    public void staffNameOnReceiptFollowsTheSetting() throws Exception {
        // CRWN-887 (QA round 3): the receipt never printed the staff; it now prints "Server: <staff>" only when
        // uiFeatureFlags.showStaffNameInReceipt is on.
        int[] heights = new int[2];
        String[] flags = {"true", "false"};
        for (int i = 0; i < 2; i++) {
            JsonObject receipt = ReceiptFixtures.fullReceipt();
            receipt.addProperty("serverStaffName", "Berlin");
            receipt.addProperty("showStaffNameInReceipt", flags[i]);
            RenderResult r = render(JobKind.RECEIPT, ReceiptFixtures.receiptPayload(receipt, false), false);
            assertFalse(r.skipReason, r.isSkipped());
            heights[i] = EscPosPreview.rasters(r.bytes).get(0).height;
        }
        assertTrue("setting on adds the Server line: " + heights[0] + " vs " + heights[1], heights[0] > heights[1]);
    }

    private void imageReceipt(String name, JsonObject receipt, boolean is58mm) throws Exception {
        RenderResult r = render(JobKind.RECEIPT, ReceiptFixtures.receiptPayload(receipt, false), is58mm);
        assertFalse(r.skipReason, r.isSkipped());
        assertEquals("receipt-image", r.layout);
        byte[] b = r.bytes;
        assertEquals(0x0A, b[0]);
        assertEquals(0x1D, b[1]);
        assertEquals(0x76, b[2]);
        assertEquals(0x30, b[3]);
        assertEquals(0x00, b[4]);
        int widthDots = is58mm ? 432 : 576;
        List<EscPosPreview.Raster> rasters = EscPosPreview.rasters(b);
        assertEquals(1, rasters.size());
        EscPosPreview.Raster raster = rasters.get(0);
        assertEquals(widthDots / 8, raster.bytesPerLine);
        assertTrue("receipt too short: " + raster.height, raster.height > 400);
        assertEquals(1 + 8 + raster.bytesPerLine * raster.height + 3, b.length);
        assertTail(b, 0x1D, 0x56, 0x01);
        assertTrue("raster is blank", blackDots(raster) > 5000);
        String tag = name + "-" + (is58mm ? "58mm" : "80mm");
        File png = writePng(raster, tag + "-printed.png");
        File canvas = writeCanvasPreview(receipt, is58mm, tag + "-canvas.png");
        System.out.println("  " + tag + ": " + raster.widthDots() + "x" + raster.height + " dots, " + b.length
                + " bytes -> " + png.getName() + ", " + canvas.getName());
    }

    // ---- text receipt ------------------------------------------------------------------------------------------

    @Test
    public void textReceipt58And80() throws Exception {
        for (boolean is58mm : new boolean[]{true, false}) {
            RenderResult r = render(JobKind.RECEIPT, ReceiptFixtures.receiptPayload(ReceiptFixtures.textReceipt(), true), is58mm);
            assertFalse(r.skipReason, r.isSkipped());
            assertEquals("receipt-text", r.layout);
            byte[] b = r.bytes;
            // printReceipt: connect, GS ! 0 (normal size), ESC a 1 (centre) ...
            assertEquals(0x1D, b[0]);
            assertEquals(0x21, b[1]);
            assertEquals(0x00, b[2]);
            assertTail(b, 0x1D, 0x56, 0x01);
            String text = EscPosPreview.text(b);
            String tag = "receipt-text-" + (is58mm ? "58mm" : "80mm");
            File txt = new File(PREVIEWS, tag + ".txt");
            try (FileOutputStream out = new FileOutputStream(txt)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            System.out.println("  " + tag + ": " + b.length + " bytes -> " + txt.getName());
            assertTrue(text, text.contains("Maghil Test"));
            assertTrue(text, text.contains("Mango Lassi"));
            assertTrue(text, text.contains("Garlic Naan"));
            assertTrue(text, text.contains("71.32"));
            int maxLine = 0;
            for (String line : text.split("\n")) maxLine = Math.max(maxLine, line.length());
            assertTrue("line wider than paper: " + maxLine, maxLine <= (is58mm ? 32 : 48));
        }
    }

    /**
     * Release-38 totals on the text receipt: code 10 (tablet: positive) and negative rows print "($x.xx)";
     * the Card Processing Fee (code 9) does not; a value that arrives as "($3.00)" is not bracketed twice.
     */
    @Test
    public void textReceiptBracketsRedeemedAndNegativeRows() throws Exception {
        JsonObject receipt = ReceiptFixtures.textReceipt();
        receipt.addProperty("countryCd", "US");
        com.google.gson.JsonArray totals = new com.google.gson.JsonArray();
        totals.add(ReceiptFixtures.total("Item Total", "57.75", "1.0"));
        totals.add(ReceiptFixtures.total("Redeemed", "2.00", "10"));
        totals.add(ReceiptFixtures.total("Adjustment", "-1.50", "7.0"));
        totals.add(ReceiptFixtures.total("Card Processing Fee", "0.47", "9.0"));
        totals.add(ReceiptFixtures.total("Stars Redeemed", "($3.00)", "10"));
        totals.add(ReceiptFixtures.total("Grand Total", "51.72", "5.0"));
        receipt.add("totals", totals);
        for (boolean is58mm : new boolean[]{true, false}) {
            RenderResult r = render(JobKind.RECEIPT, ReceiptFixtures.receiptPayload(receipt, true), is58mm);
            assertFalse(r.skipReason, r.isSkipped());
            String text = EscPosPreview.text(r.bytes);
            assertTrue(text, text.contains("($2.00)"));
            assertTrue(text, text.contains("($1.50)"));
            assertTrue(text, text.contains("($3.00)"));
            assertFalse(text, text.contains("(($3.00)"));
            assertFalse(text, text.contains("$-1.50") || text.contains(" -1.50"));
            assertFalse("code 9 is a charge", text.contains("($0.47)"));
            assertTrue(text, text.contains("0.47"));
            assertTrue(text, text.contains("51.72"));
        }
        // Image receipt: same rows render without throwing (the pre-bracketed value is not parsed as a number).
        RenderResult img = render(JobKind.RECEIPT, ReceiptFixtures.receiptPayload(receipt, false), false);
        assertFalse(img.skipReason, img.isSkipped());
        assertEquals("receipt-image", img.layout);
    }

    // ---- EOD ---------------------------------------------------------------------------------------------------

    @Test
    public void eodReport58And80() throws Exception {
        for (boolean is58mm : new boolean[]{true, false}) {
            eod("eod-report", ReceiptFixtures.eodPayload(ReceiptFixtures.eodReport()), is58mm);
        }
    }

    @Test
    public void eodItemReport58And80() throws Exception {
        for (boolean is58mm : new boolean[]{true, false}) {
            eod("eod-items", ReceiptFixtures.itemReportsPayload(ReceiptFixtures.itemReports()), is58mm);
        }
    }

    /** EOD stream = GS v 0 (383 / 631 dots — the legacy targetWidth; 631 = DantSu mmToPx(79 mm)), GS V 1. */
    private void eod(String name, String payload, boolean is58mm) throws Exception {
        RenderResult r = render(JobKind.EOD, payload, is58mm);
        assertFalse(r.skipReason, r.isSkipped());
        assertEquals("eod", r.layout);
        byte[] b = r.bytes;
        assertEquals(0x1D, b[0]);
        assertEquals(0x76, b[1]);
        assertEquals(0x30, b[2]);
        int widthDots = is58mm ? 383 : new AsyncEscPosPrinter(null, 203, 79f, 46).mmToPx(79f);
        EscPosPreview.Raster raster = EscPosPreview.rasters(b).get(0);
        assertEquals((widthDots + 7) / 8, raster.bytesPerLine);
        assertEquals(8 + raster.bytesPerLine * raster.height + 3, b.length);
        assertTail(b, 0x1D, 0x56, 0x01);
        assertTrue("raster is blank", blackDots(raster) > 2000);
        String tag = name + "-" + (is58mm ? "58mm" : "80mm");
        File png = writePng(raster, tag + "-printed.png");
        System.out.println("  " + tag + ": " + raster.widthDots() + "x" + raster.height + " dots, " + b.length
                + " bytes -> " + png.getName());
    }

    // ---- misc --------------------------------------------------------------------------------------------------

    // ---- aggregator (Zomato / Swiggy) OTP + order-id QR ---------------------------------------------------------

    private static JsonObject withAggregator(JsonObject receipt) {
        JsonObject r = receipt.deepCopy();
        r.addProperty("aggregatorName", "Swiggy");
        r.addProperty("aggregatorOtp", "5566");
        r.addProperty("aggregatorOrderId", "7012345678");
        return r;
    }

    private static int imageHeight(JsonObject receipt, boolean is58mm) {
        RenderResult r = render(JobKind.RECEIPT, ReceiptFixtures.receiptPayload(receipt, false), is58mm);
        assertFalse(r.skipReason, r.isSkipped());
        return EscPosPreview.rasters(r.bytes).get(0).height;
    }

    /** Both image receipts grow by the two text lines plus the 40%-width QR (172 px on 58 mm, 230 on 80 mm). */
    @Test
    public void imageReceiptsDrawTheAggregatorLinesAndQr() {
        for (JsonObject base : new JsonObject[]{ReceiptFixtures.fullReceipt(), ReceiptFixtures.tipReceipt()}) {
            for (boolean is58mm : new boolean[]{true, false}) {
                int qr = (int) ((is58mm ? 432 : 576) * 0.4f);
                int grew = imageHeight(withAggregator(base), is58mm) - imageHeight(base, is58mm);
                assertTrue("image receipt grew by " + grew + " px", grew >= qr);
            }
        }
    }

    /** Text receipt: the "Swiggy OTP" / "Swiggy Order ID" lines, then a raster QR image. */
    @Test
    public void textReceiptPrintsTheAggregatorLinesAndQr() {
        RenderResult plain = render(JobKind.RECEIPT, ReceiptFixtures.receiptPayload(ReceiptFixtures.textReceipt(), true), true);
        RenderResult r = render(JobKind.RECEIPT,
                ReceiptFixtures.receiptPayload(withAggregator(ReceiptFixtures.textReceipt()), true), true);
        assertFalse(r.skipReason, r.isSkipped());
        String text = EscPosPreview.text(r.bytes);
        assertTrue(text, text.contains("Swiggy OTP: 5566"));
        assertTrue(text, text.contains("Swiggy Order ID: 7012345678"));
        assertEquals(EscPosPreview.rasters(plain.bytes).size() + 1, EscPosPreview.rasters(r.bytes).size());
    }

    @Test
    public void receiptWithoutJsonIsSkipped() {
        RenderResult r = render(JobKind.RECEIPT, "{\"textReceipt\":false}", true);
        assertTrue(r.isSkipped());
    }

    @Test
    public void rendersAreDeterministic() {
        String payload = ReceiptFixtures.receiptPayload(ReceiptFixtures.fullReceipt(), false);
        byte[] a = render(JobKind.RECEIPT, payload, false).bytes;
        byte[] b = render(JobKind.RECEIPT, payload, false).bytes;
        assertTrue(java.util.Arrays.equals(a, b));
    }

    // ---- helpers -----------------------------------------------------------------------------------------------

    private static RenderResult render(JobKind kind, String payload, boolean is58mm) {
        PrintJob job = new PrintJob();
        job.jobId = "test";
        job.kind = kind;
        job.payloadJson = payload;
        PrinterConfig printer = new PrinterConfig();
        printer.id = "p1";
        printer.is58mm = is58mm;
        return RENDERER.render(job, printer, System.currentTimeMillis());
    }

    private static void assertTail(byte[] b, int... tail) {
        for (int i = 0; i < tail.length; i++) {
            assertEquals("tail byte " + i, (byte) tail[i], b[b.length - tail.length + i]);
        }
    }

    private static int blackDots(EscPosPreview.Raster r) {
        int n = 0;
        for (byte x : r.data) n += Integer.bitCount(x & 0xFF);
        return n;
    }

    private static File writePng(EscPosPreview.Raster r, String fileName) throws IOException {
        File f = new File(PREVIEWS, fileName);
        ImageIO.write(r.toImage(), "png", f);
        return f;
    }

    /** The anti-aliased canvas before scaling/thresholding (PrintUtil's private image builders). */
    private static File writeCanvasPreview(JsonObject receipt, boolean is58mm, String fileName) throws Exception {
        ReceiptPojo pojo = new Gson().fromJson(receipt.toString(), ReceiptPojo.class);
        boolean tipOrTxn = pojo.getEodTipConfig() != null
                && (pojo.getEodTipConfig().isEodTipEnabled() || pojo.getEodTipConfig().isTransactionReceipt());
        Method m = PrintUtil.class.getDeclaredMethod(tipOrTxn ? "generateEodTipReceiptImageFromJson" : "generateReceiptImageFromJson",
                Context.class, ReceiptPojo.class, boolean.class);
        m.setAccessible(true);
        Bitmap bmp = (Bitmap) m.invoke(null, new Context(), pojo, is58mm);
        assertNotNull(bmp);
        File f = new File(PREVIEWS, fileName);
        ImageIO.write(bmp.toBufferedImage(), "png", f);
        return f;
    }
}
