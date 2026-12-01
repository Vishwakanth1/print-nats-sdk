package com.magilhub.printnats.rules;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.magilhub.printnats.model.Receipt;
import com.magilhub.printnats.render.KotLineDesc;
import com.magilhub.printnats.render.KotLines;

import org.junit.Test;
import org.threeten.bp.ZoneId;

import java.util.ArrayList;
import java.util.List;

import static com.magilhub.printnats.rules.RulesFixtures.order;
import static com.magilhub.printnats.rules.RulesFixtures.restaurant;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Zomato (via UrbanPiper) rider OTP / channel order id for Indian outlets: derived from orderSourceDetail into
 * aggregatorName / aggregatorOtp / aggregatorOrderId on the KOT payload, and printed as "Zomato OTP: ..." /
 * "Zomato Order ID: ...". Every other order / outlet keeps its payload key-for-key unchanged.
 */
public class AggregatorPrintInfoTest {
    private final PrintDates dates = new PrintDates(ZoneId.of("Asia/Kolkata"));

    private static JsonObject j(String singleQuoted) {
        return JsonParser.parseString(singleQuoted.replace('\'', '"')).getAsJsonObject();
    }

    private static JsonObject detail(String provider, String channel, String otp, String channelOrderId) {
        JsonObject d = new JsonObject();
        d.addProperty("serviceProvider", provider);
        d.addProperty("channel", channel);
        if (otp != null) d.addProperty("orderOtp", otp);
        if (channelOrderId != null) d.addProperty("channelOrderId", channelOrderId);
        return d;
    }

    private static JsonObject orderWith(JsonObject detail, boolean asString) {
        JsonObject o = order("OT-P");
        if (asString) o.addProperty("orderSourceDetail", detail.toString());
        else o.add("orderSourceDetail", detail);
        return o;
    }

    private static Restaurant restaurantIn() {
        Restaurant r = restaurant(null);
        r.raw.addProperty("country", "IN");
        return r;
    }

    // ---- helper ------------------------------------------------------------------------------------

    @Test
    public void zomatoViaUrbanPiperInIndia_stringAndObjectDetail() {
        for (boolean asString : new boolean[]{true, false}) {
            AggregatorPrintInfo info = AggregatorPrintInfo.of(
                    orderWith(detail("urbanpiper", "zomato", " 4821 ", " 7012345678 "), asString), "IN");
            assertNotNull(info);
            assertEquals("Zomato", info.name);
            assertEquals("4821", info.otp);
            assertEquals("7012345678", info.orderId);
        }
    }

    @Test
    public void orderSourceNoIsTheOrderIdFallback() {
        JsonObject d = detail("URBANPIPER", "ZOMATO", "1111", null);
        d.addProperty("orderSourceNo", "ZO-99");
        assertEquals("ZO-99", AggregatorPrintInfo.of(orderWith(d, true), "IN").orderId);
    }

    /** Swiggy and Zomato: OTP from orderOtp; riderOtp (last 4 of the phone on older orders) is never printed. */
    @Test
    public void otpComesFromOrderOtpForSwiggyAndZomato() {
        JsonObject d = detail("UrbanPiper", "swiggy", " 5566 ", "SW-123");
        d.addProperty("riderOtp", "9999");
        AggregatorPrintInfo info = AggregatorPrintInfo.of(orderWith(d, true), "IN");
        assertNotNull(info);
        assertEquals("Swiggy", info.name);
        assertEquals("5566", info.otp);
        assertEquals("SW-123", info.orderId);

        JsonObject z = detail("URBANPIPER", "ZOMATO", null, "ZO-1");
        z.addProperty("riderOtp", "9999");
        AggregatorPrintInfo zi = AggregatorPrintInfo.of(orderWith(z, false), "IN");
        assertEquals("", zi.otp);
        assertEquals("ZO-1", zi.orderId);
    }

    @Test
    public void absentOutsideIndiaForOtherChannelsOrProviders() {
        assertNull(AggregatorPrintInfo.of(orderWith(detail("URBANPIPER", "ZOMATO", "1", "2"), true), "US"));
        assertNull(AggregatorPrintInfo.of(orderWith(detail("URBANPIPER", "SWIGGY", "1", "2"), true), "US"));
        assertNull(AggregatorPrintInfo.of(orderWith(detail("URBANPIPER", "ZOMATO", "1", "2"), true), null));
        assertNull(AggregatorPrintInfo.of(orderWith(detail("URBANPIPER", "MAGICPIN", "1", "2"), true), "IN"));
        assertNull(AggregatorPrintInfo.of(orderWith(detail("OTHER", "SWIGGY", "1", "2"), true), "IN"));
        assertNull(AggregatorPrintInfo.of(orderWith(detail("OTHER", "ZOMATO", "1", "2"), true), "IN"));
        assertNull(AggregatorPrintInfo.of(orderWith(detail("URBANPIPER", "ZOMATO", " ", ""), true), "IN"));
        JsonObject bad = order("OT-P");
        bad.addProperty("orderSourceDetail", "{not json");
        assertNull(AggregatorPrintInfo.of(bad, "IN"));
        assertNull(AggregatorPrintInfo.of(order("OT-P"), "IN"));
    }

    // ---- customer phone and Swiggy PIN on the KOT / receipt (CRWN-825) -----------------------------------

    private static JsonObject withSource(JsonObject detail, String sourceName, String phone) {
        JsonObject o = orderWith(detail, true);
        o.addProperty("orderSourceName", sourceName);
        o.addProperty("phone", phone);
        return o;
    }

    @Test
    public void kotKeepsTheCustomerNumberForSwiggyAndZomato() {
        KotPayloadBuilder b = new KotPayloadBuilder(restaurantIn(), dates);
        JsonObject zomato = withSource(detail("URBANPIPER", "ZOMATO", "4821", "ZO-1"), "Zomato", "8552228111");
        assertEquals("8552228111", Json.str(b.kot(zomato, null, false), "phone"));
        JsonObject swiggy = withSource(detail("URBANPIPER", "SWIGGY", "5566", "SW-1"), "Swiggy", "8552228111");
        assertEquals("8552228111", Json.str(b.kot(swiggy, null, false), "phone"));
    }

    @Test
    public void kotAndReceiptAddSwiggysPinToTheMaskedNumber() {
        JsonObject d = detail("URBANPIPER", "SWIGGY", "5566", "SW-1");
        JsonObject action = new JsonObject();
        action.addProperty("action", "fetch_customer_data");
        action.addProperty("pin", "4821");
        d.add("upFeatureAction", action);
        JsonObject o = withSource(d, "Swiggy", "08047123456");
        assertEquals("08047123456  PIN: 4821",
                Json.str(new KotPayloadBuilder(restaurantIn(), dates).kot(o, null, false), "phone"));
        assertEquals("08047123456  PIN: 4821", AggregatorPrintInfo.phoneWithPin(o, "08047123456"));
        assertEquals("no number, no PIN line", "", AggregatorPrintInfo.phoneWithPin(o, " "));
    }

    @Test
    public void otherThirdPartyOrdersStillPrintNoNumberOnTheKot() {
        JsonObject kh = order("OT-P");
        kh.addProperty("orderSourceName", "KitchenHub");
        kh.addProperty("phone", "8552228111");
        assertEquals("", Json.str(new KotPayloadBuilder(restaurantIn(), dates).kot(kh, null, false), "phone"));
        JsonObject usZomato = withSource(detail("URBANPIPER", "ZOMATO", "1", "2"), "Zomato", "8552228111");
        assertEquals("outside India: unchanged rule", "",
                Json.str(new KotPayloadBuilder(restaurant(null), dates).kot(usZomato, null, false), "phone"));
    }

    // ---- KotPayloadBuilder -------------------------------------------------------------------------

    @Test
    public void kotAndEditKotCarryTheFieldsForIndianZomatoOrders() {
        KotPayloadBuilder b = new KotPayloadBuilder(restaurantIn(), dates);
        JsonObject o = orderWith(detail("URBANPIPER", "ZOMATO", "4821", "7012345678"), true);
        for (JsonObject p : new JsonObject[]{b.kot(o, null, false), b.editKot(o)}) {
            assertEquals("Zomato", Json.str(p, "aggregatorName"));
            assertEquals("4821", Json.str(p, "aggregatorOtp"));
            assertEquals("7012345678", Json.str(p, "aggregatorOrderId"));
        }
    }

    @Test
    public void kotPayloadUnchangedForUsOutletOrOtherChannel() {
        JsonObject zomato = orderWith(detail("URBANPIPER", "ZOMATO", "4821", "7012345678"), false);
        JsonObject swiggy = orderWith(detail("URBANPIPER", "MAGICPIN", "4821", "7012345678"), false);
        KotPayloadBuilder us = new KotPayloadBuilder(restaurant(null), dates);
        KotPayloadBuilder in = new KotPayloadBuilder(restaurantIn(), dates);
        for (JsonObject p : new JsonObject[]{us.kot(zomato, null, false), us.editKot(zomato),
                in.kot(swiggy, null, false), in.editKot(swiggy)}) {
            assertFalse(p.has("aggregatorName"));
            assertFalse(p.has("aggregatorOtp"));
            assertFalse(p.has("aggregatorOrderId"));
        }
    }

    @Test
    public void appProvidedValuesAreNotOverwritten() {
        JsonObject o = orderWith(detail("URBANPIPER", "ZOMATO", "4821", "7012345678"), true);
        o.addProperty("aggregatorOtp", "9999");
        JsonObject p = new KotPayloadBuilder(restaurantIn(), dates).kot(o, null, false);
        assertEquals("9999", Json.str(p, "aggregatorOtp"));
        assertFalse(p.has("aggregatorOrderId"));
        assertFalse(p.has("aggregatorName"));
    }

    // ---- rendering ---------------------------------------------------------------------------------

    @Test
    public void receiptModelLabelsAndKotLines() {
        Receipt r = new Gson().fromJson(j("{'orderNo':'042217','buzzerNo':'17','isAutoPrint':true,'items':[],"
                + "'aggregatorOtp':'4821','aggregatorOrderId':'7012345678'}"), Receipt.class);
        assertEquals("Zomato OTP: 4821", r.aggregatorOtpLine()); // blank name → "Zomato"
        assertEquals("Zomato Order ID: 7012345678", r.aggregatorOrderIdLine());
        List<String> texts = new ArrayList<>();
        List<KotLineDesc> lines = KotLines.build(r, false, null, 46, 2, "title");
        for (KotLineDesc d : lines) texts.add(d.text == null ? "" : d.text.trim());
        int buzzer = texts.indexOf("Buzzer #: 17");
        assertTrue(buzzer >= 0);
        assertEquals("Zomato OTP: 4821", texts.get(buzzer + 1));
        assertEquals("Zomato Order ID: 7012345678", texts.get(buzzer + 2));
        // QR of the bare order id, centred, straight under the Order ID line.
        KotLineDesc qr = lines.get(buzzer + 3);
        assertEquals(KotLineDesc.QR, qr.size);
        assertEquals("7012345678", qr.text);
        assertTrue(qr.center);

        Receipt swiggy = new Gson().fromJson(j("{'orderNo':'1','items':[],'isAutoPrint':true,"
                + "'aggregatorName':'Swiggy','aggregatorOtp':'5566'}"), Receipt.class);
        assertEquals("Swiggy OTP: 5566", swiggy.aggregatorOtpLine());
        for (KotLineDesc d : KotLines.build(swiggy, false, null, 46, 2, "title")) {
            assertFalse("no order id → no QR", d.size == KotLineDesc.QR);
        }

        Receipt plain = new Gson().fromJson(j("{'orderNo':'1','items':[],'isAutoPrint':true}"), Receipt.class);
        assertNull(plain.aggregatorOtpLine());
        assertNull(plain.aggregatorOrderIdLine());
        for (KotLineDesc d : KotLines.build(plain, false, null, 46, 2, "title")) {
            assertFalse(d.text != null && d.text.contains("Zomato"));
            assertFalse(d.size == KotLineDesc.QR);
        }
    }

    @Test
    public void itemNoteIsLabelledOnlyOnAggregatorKots() {
        String items = "'items':[{'itemName':'Dosa','quantity':'1','comment':'No onion'}]";
        Receipt up = new Gson().fromJson(j("{'orderNo':'1','isAutoPrint':true,'aggregatorName':'Swiggy',"
                + "'aggregatorOrderId':'SW-1'," + items + "}"), Receipt.class);
        Receipt plain = new Gson().fromJson(j("{'orderNo':'1','isAutoPrint':true," + items + "}"), Receipt.class);
        List<String> upTexts = new ArrayList<>();
        for (KotLineDesc d : KotLines.build(up, false, null, 46, 2, "title")) upTexts.add(d.text == null ? "" : d.text.trim());
        List<String> plainTexts = new ArrayList<>();
        for (KotLineDesc d : KotLines.build(plain, false, null, 46, 2, "title")) plainTexts.add(d.text == null ? "" : d.text.trim());
        assertTrue(upTexts.contains("Note: No Onion"));
        assertTrue(plainTexts.contains("No Onion"));
        assertFalse(plainTexts.contains("Note: No Onion"));
    }

    /** Thermal text KOT: printer-side QR (GS ( k, model 2) storing the order id; the T6 rasteriser gets the QR line. */
    @Test
    public void thermalKotPrintsTheOrderIdQr() {
        Receipt r = com.magilhub.printnats.render.KotT6ImageModeTest.t6Receipt();
        r.setAggregatorName("Zomato");
        r.setAggregatorOtp("4821");
        r.setAggregatorOrderId("7012345678");
        com.magilhub.printnats.render.RenderResult res = com.magilhub.printnats.render.ThermalKotRenderer.render(
                r, "Tandoor", true, true, 0, System.currentTimeMillis());
        String ascii = new String(res.bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTrue(ascii.contains("Zomato Order ID: 7012345678"));
        // store-data: GS ( k pL pH 31 50 30 <data>, then print: GS ( k 03 00 31 51 30
        String gsK = (char) 0x1D + "(k";
        assertTrue(ascii.contains(gsK + (char) 13 + (char) 0 + "1P07012345678" + gsK + (char) 3 + (char) 0 + "1Q0"));

        final List<KotLineDesc> seen = new ArrayList<>();
        com.magilhub.printnats.render.ThermalKotRenderer.render(r, "Tandoor", true, true, 0,
                System.currentTimeMillis(), (lines, is58mm) -> { seen.addAll(lines); return null; });
        boolean hasQr = false;
        for (KotLineDesc d : seen) hasQr |= d.size == KotLineDesc.QR && "7012345678".equals(d.text);
        assertTrue("the rasteriser is handed the QR line", hasQr);

        r.setAggregatorOrderId(null);
        String noId = new String(com.magilhub.printnats.render.ThermalKotRenderer.render(
                r, "Tandoor", true, true, 0, System.currentTimeMillis()).bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertFalse(noId.contains("\u001D(k"));
    }
}
