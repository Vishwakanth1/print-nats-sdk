package com.magilhub.printnats.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.magilhub.printnats.rules.receipt.Js;
import com.magilhub.printnats.rules.receipt.ReceiptServices;

import org.junit.Test;
import org.threeten.bp.Clock;
import org.threeten.bp.Instant;
import org.threeten.bp.ZoneId;
import org.threeten.bp.ZoneOffset;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * QA workbook "Printer Cases -Offer" (TC 01–18) on the SDK's receipt builder (the tablet's main receipt path).
 *
 * The fixtures in resources/qa-printer are the order JSON maghilOrder's printReceiptViaSdk hands the SDK for each case,
 * dumped by maghilOrder src/features/printers/__tests__/qa/printerOfferCases.test.ts (QA_DUMP_DIR) from orders built
 * offline on its local database. Expected lines = Release-38 useNetworkPrintService.tsx:1039-1110 (one line per named
 * offer, "(name - promo)" + bracketed amount, the "Discount" heading on the first; percentages print only as part
 * of the configured offer name).
 */
public class QaPrinterOfferCasesTest {

    private static final PrintDates DATES = new PrintDates(ZoneId.of("America/Chicago"));
    private static final Clock NOW = Clock.fixed(Instant.parse("2026-09-23T19:15:00Z"), ZoneOffset.UTC);
    private final ReceiptPayloadBuilder builder = new ReceiptPayloadBuilder(DATES, NOW);

    private static JsonObject j(String singleQuoted) {
        return JsonParser.parseString(singleQuoted.replace('\'', '"')).getAsJsonObject();
    }

    private static Restaurant restaurant() {
        return new Restaurant(j("{'id':'L1','branchName':'Grill','country':'US','timeZoneCd':'America/Chicago',"
                + "'orderTypes':[{'id':'OT-P','typeGroup':'P'}],'cards':[],'uiFeatureFlags':{}}"));
    }

    private static final class NoServices implements ReceiptServices {
        @Override public JsonObject loyaltyOrderPointReceipt(String orderId) { return null; }
        @Override public String payQrUrl(JsonObject order, Restaurant restaurant) { return ""; }
        @Override public boolean isDataCapDevice() { return false; }
        @Override public double cardProcessingSurcharge(String key) { return 0; }
        @Override public String imageBaseUrl() { return "https://img.test/"; }
    }

    /** A paid pickup order carrying the fixture's items / totals / offerDetails. */
    private static JsonObject order(String tc) {
        InputStream in = QaPrinterOfferCasesTest.class.getResourceAsStream("/qa-printer/printer-" + tc + ".json");
        assertNotNull("fixture " + tc + " (run the maghilOrder test with QA_DUMP_DIR)", in);
        JsonObject f = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject o = j("{'orderId':'ORD-QA','orderNo':'00001A','orderTypeId':'OT-P','orderSource':'I',"
                + "'orderDate':'2026-09-23T00:00:00Z','orderTime':'1970-01-01T19:00:00Z','fullName':'','phone':'',"
                + "'comment':'','tableName':null,'transactions':[],'transactionsWithTip':[],'isTransactionCompleted':false}");
        o.add("items", f.get("items"));
        o.add("totals", f.get("totals"));
        if (f.has("offerDetails") && !f.get("offerDetails").isJsonNull()) o.add("offerDetails", f.get("offerDetails"));
        return o;
    }

    /** The printed code-6 block: "title=value" for every code-6 row of the payload. */
    private List<String> discountBlock(String tc) {
        JsonObject p = builder.build(order(tc), restaurant(), new NoServices()).payload;
        List<String> out = new ArrayList<>();
        for (JsonElement t : p.getAsJsonArray("totals")) {
            String code = Js.toStringOrNull(Js.get(t, "code"));
            if (code != null && (code.equals("6") || code.startsWith("6."))) {
                out.add(Js.toStringOrNull(Js.get(t, "title")) + "=" + Js.toStringOrNull(Js.get(t, "value")));
            }
        }
        return out;
    }

    private static String itemTotal(JsonObject p) {
        for (JsonElement t : p.getAsJsonArray("totals")) {
            if ("Item Total".equals(Js.toStringOrNull(Js.get(t, "title")))) return Js.toStringOrNull(Js.get(t, "value"));
        }
        return null;
    }

    /** Item rows come in line order: compare as a set, the heading on the first row. */
    private static void assertBlock(List<String> expected, List<String> actual) {
        assertEquals(actual.toString(), expected.size(), actual.size());
        if (!actual.isEmpty()) assertTrue(actual.toString(), actual.get(0).startsWith("Discount\n"));
        List<String> a = new ArrayList<>();
        for (String s : actual) a.add(s.replace("Discount\n", ""));
        List<String> e = new ArrayList<>(expected);
        Collections.sort(a);
        Collections.sort(e);
        assertEquals(e, a);
    }

    @Test public void tc01_orderLevel20() {
        assertEquals(Arrays.asList("Discount\n(Order Level Offer 20%)=($8.00)"), discountBlock("TC01"));
    }

    @Test public void tc02_itemLevel15() {
        assertEquals(Arrays.asList("Discount\n(Item Offer 15%)=($3.00)"), discountBlock("TC02"));
    }

    @Test public void tc03_differentItemOffers() {
        assertBlock(Arrays.asList("(Burger 10%)=($2.00)", "(Fries 20%)=($4.00)"), discountBlock("TC03"));
    }

    @Test public void tc04_itemOfferPlusCustomDiscount() {
        assertEquals(Arrays.asList("Discount\n(Item Offer 15%)=($3.00)", "(Custom discount)=($2.00)"), discountBlock("TC04"));
    }

    @Test public void tc05_freeItemPlusItemOffer() {
        assertBlock(Arrays.asList("(Burger 10%)=($2.00)", "(Free Cookie)=($3.00)"), discountBlock("TC05"));
    }

    @Test public void tc06_freeItemItemOfferOrderOffer_orderAmountOnce() {
        List<String> block = discountBlock("TC06");
        assertBlock(Arrays.asList("(Burger 10%)=($2.00)", "(Free Cookie)=($3.00)", "(Order Level Offer 20%)=($5.60)"), block);
        for (String s : block) assertFalse(s, s.startsWith("Order Level Discount"));
    }

    @Test public void tc07_exclusive25() {
        assertEquals(Arrays.asList("Discount\n(Exclusive 25%)=($10.00)"), discountBlock("TC07"));
    }

    @Test public void tc08_offerFromScroll() {
        assertEquals(Arrays.asList("Discount\n(Order Level Offer 20%)=($8.00)"), discountBlock("TC08"));
    }

    @Test public void tc09_splitReceiptOnlyThatSplitsOffers() {
        assertBlock(Arrays.asList("(Burger 10%)=($2.00)", "(Order Level Offer 20%)=($3.60)"), discountBlock("TC09A"));
        assertEquals("pre-offer Item Total of split A", "20", itemTotal(builder.build(order("TC09A"), restaurant(), new NoServices()).payload));
        assertEquals(Collections.emptyList(), discountBlock("TC09B"));
    }

    @Test public void tc10_minSpendMet() {
        assertEquals(Arrays.asList("Discount\n(Min Spend 20%)=($8.00)"), discountBlock("TC10"));
    }

    @Test public void tc11_belowMinSpend_noOfferLine() {
        assertEquals(Collections.emptyList(), discountBlock("TC11"));
    }

    @Test public void tc12_freeItemVoided() {
        assertEquals(Arrays.asList("Discount\n(Free Cookie)=($3.00)"), discountBlock("TC12-before"));
        assertEquals(Collections.emptyList(), discountBlock("TC12"));
    }

    @Test public void tc13_freeItemBelowMinSpend() {
        assertEquals(Arrays.asList("Discount\n(Free Cookie over $20)=($3.00)"), discountBlock("TC13-before"));
        assertEquals(Collections.emptyList(), discountBlock("TC13"));
    }

    @Test public void tc14_notEligible() {
        assertEquals(Collections.emptyList(), discountBlock("TC14"));
    }

    @Test public void tc15_itemRemoved() {
        assertEquals(Collections.emptyList(), discountBlock("TC15"));
    }

    @Test public void tc16_orderOfferRemoved() {
        assertEquals(Collections.emptyList(), discountBlock("TC16"));
    }

    @Test public void tc17_quantityBelowEligibility() {
        assertEquals(Collections.emptyList(), discountBlock("TC17"));
    }

    @Test public void tc18_quantityIncreased() {
        assertEquals(Arrays.asList("Discount\n(Min Spend 20%)=($10.00)"), discountBlock("TC18"));
    }

    /** Spring-shaped input (offer discount under "Discount"), unchanged R38 rule: the tablet now sends this shape. */
    @Test public void springShapedOrderLevelRowIsReplaced_tabletShapedIsNot() {
        JsonObject o = order("TC01");
        JsonArray totals = o.getAsJsonArray("totals");
        for (JsonElement t : totals) {
            if ("Discount".equals(Js.toStringOrNull(Js.get(t, "title")))) t.getAsJsonObject().addProperty("title", "Order Level Discount");
        }
        List<String> out = new ArrayList<>();
        for (JsonElement t : builder.build(o, restaurant(), new NoServices()).payload.getAsJsonArray("totals")) {
            if (Js.toStringOrNull(Js.get(t, "code")).startsWith("6")) out.add(Js.toStringOrNull(Js.get(t, "title")));
        }
        // the SDK (as Release-38) does not name an "Order Level Discount" row — why the tablet hands it "Discount"
        assertEquals(Arrays.asList("Order Level Discount"), out);
    }
}
