package com.magilhub.printnats.pipeline;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.magilhub.printnats.queue.PrinterConfig;
import com.magilhub.printnats.rules.DeviceList;
import com.magilhub.printnats.rules.KotRouter;
import com.magilhub.printnats.rules.RulesFixtures;
import org.junit.Test;

import java.util.HashSet;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * QA (A2b Demo1, 30 Nov): the default KOT printer "Both" is also tagged GRIDDLE. Every row of the default KOT printer
 * is the master KOT printer, so its one row got the master ticket AND the GRIDDLE ticket under the same job id, and the
 * queue dropped the second: Master KOT printed, the station KOT never did.
 */
public class KotJobIdTest {

    private static List<KotRouter.Ticket> route(String devicesJson, String itemsJson) {
        JsonArray devices = JsonParser.parseString(devicesJson).getAsJsonArray();
        List<PrinterConfig> printers = DeviceList.printers(devices, "TAB1", RulesFixtures.restaurant(null));
        JsonObject payload = new JsonObject();
        payload.addProperty("orderNo", "001403");
        payload.add("items", JsonParser.parseString(itemsJson));
        return KotRouter.route(payload, printers);
    }

    private static final String ITEM = "[{\"itemName\":\"Chicken Tandoori\",\"masterKOT\":true,\"cuisineId\":\"griddle\"}]";

    @Test
    public void defaultPrinterTaggedToAStationGetsBothTicketsWithDistinctIds() {
        String devices = "[{\"id\":\"BOTH\",\"deviceType\":\"PRINTER\",\"printTo\":\"ORDER\",\"isDefault\":1,"
                + "\"tagIds\":[\"griddle\"],\"deviceIdentifier\":\"192.168.29.242\",\"deviceName\":\"Both\"},"
                + "{\"id\":\"CHN\",\"deviceType\":\"PRINTER\",\"printTo\":\"ORDER\",\"isDefault\":0,"
                + "\"tagIds\":[\"griddle\"],\"deviceIdentifier\":\"192.168.20.2\",\"deviceName\":\"chn\"}]";
        List<KotRouter.Ticket> tickets = route(devices, ITEM);
        assertEquals("master on Both, GRIDDLE on Both, GRIDDLE on chn", 3, tickets.size());
        List<String> ids = PrintPipeline.kotJobIds("m1", tickets);
        assertEquals("every ticket keeps its own job (none dropped as a duplicate)", 3, new HashSet<>(ids).size());
        assertTrue(ids.contains("m1|BOTH#griddle#master"));
        assertTrue(ids.contains("m1|BOTH#griddle"));
        assertTrue(ids.contains("m1|CHN#griddle"));
    }

    @Test
    public void otherSetupsKeepTheirUsualJobIds() {
        // Master KOT printer with no station tag, and a separate GRIDDLE printer: ids unchanged.
        String devices = "[{\"id\":\"EXPO\",\"deviceType\":\"PRINTER\",\"printTo\":\"ORDER\",\"isDefault\":1,"
                + "\"tagIds\":[\"\"],\"deviceIdentifier\":\"10.0.0.1\",\"deviceName\":\"Expo\"},"
                + "{\"id\":\"GRL\",\"deviceType\":\"PRINTER\",\"printTo\":\"ORDER\",\"isDefault\":0,"
                + "\"tagIds\":[\"griddle\"],\"deviceIdentifier\":\"10.0.0.2\",\"deviceName\":\"Griddle\"}]";
        List<KotRouter.Ticket> tickets = route(devices, ITEM);
        assertEquals(2, tickets.size());
        List<String> ids = PrintPipeline.kotJobIds("m1", tickets);
        assertTrue(ids.contains("m1|EXPO#"));
        assertTrue(ids.contains("m1|GRL#griddle"));
    }
}
