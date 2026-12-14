package com.magilhub.printnats.render;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.magilhub.printnats.model.Receipt;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class UrbanPiperKotHeadlineTest {
    private static final Gson GSON = new Gson();

    private static Receipt receipt(String templateNo, boolean urbanPiper) {
        Date now = new Date();
        JsonObject r = new JsonObject();
        r.addProperty("templateNo", templateNo);
        r.addProperty("currentDate", new SimpleDateFormat("MM/dd/yy").format(now));
        r.addProperty("currentTime", new SimpleDateFormat("hh:mm a").format(now));
        r.addProperty("orderNo", "000010");
        r.addProperty("orderDate", "14Dec");
        r.addProperty("orderTime", "11:49 AM");
        r.addProperty("orderTypeGroup", "Delivery");
        r.addProperty("orderType", "T");
        r.addProperty("isAutoPrint", true);
        r.addProperty("isPaymentDone", true);
        r.addProperty("showUpperCaseItemName", "false");
        if (urbanPiper) {
            r.addProperty("orderSourceName", "");
            r.addProperty("urbanPiperPlatform", "Swiggy");
            r.addProperty("urbanPiperOrder", true);
        }
        JsonArray items = new JsonArray();
        JsonObject it = new JsonObject();
        it.addProperty("quantity", "1");
        it.addProperty("itemName", "Honey Chicken");
        it.addProperty("categoryName", "Chicken");
        it.add("options", new JsonArray());
        items.add(it);
        r.add("items", items);
        return GSON.fromJson(r, Receipt.class);
    }

    private static String thermal(Receipt r) {
        RenderResult res = ThermalKotRenderer.render(r, "Expo", false, false, 0, System.currentTimeMillis());
        assertFalse(res.isSkipped());
        return new String(res.bytes, StandardCharsets.ISO_8859_1);
    }

    @Test
    public void urbanPiperHeadlineIsThePlatform() {
        assertEquals("Swiggy", KotText.orderTypeHeadline(receipt("3", true)));
    }

    @Test
    public void otherOrdersKeepTheOrderType() {
        assertEquals("Delivery", KotText.orderTypeHeadline(receipt("3", false)));
    }

    @Test
    public void defaultTemplateKotHeadsAnUrbanPiperOrderWithThePlatform() {
        String kot = thermal(receipt("3", true));
        assertTrue(kot.contains("Swiggy"));
        assertFalse(kot.contains("Delivery"));
    }

    @Test
    public void defaultTemplateKotOfOtherOrdersIsUnchanged() {
        assertTrue(thermal(receipt("3", false)).contains("Delivery"));
    }
}
