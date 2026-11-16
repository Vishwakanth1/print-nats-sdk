package com.magilhub.printnats.rules;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * The aggregator (Zomato / Swiggy via UrbanPiper) OTP and channel order id printed on the customer receipt and
 * the KOT of an Indian outlet as "Zomato OTP: ..." / "Swiggy Order ID: ..." (plus a QR of the order id).
 *
 * <p>Wire fields (shared with the app, which may set them itself): {@code aggregatorName}, {@code aggregatorOtp},
 * {@code aggregatorOrderId}. They are only derived for an outlet whose country is "IN" and an order whose
 * {@code orderSourceDetail} (a JSON string or an object) says {@code serviceProvider} = URBANPIPER and
 * {@code channel} = ZOMATO (OTP = {@code riderOtp}) or SWIGGY (no OTP — order id + QR only); every other payload
 * stays key-for-key identical.
 */
public final class AggregatorPrintInfo {
    public static final String NAME = "aggregatorName";
    public static final String OTP = "aggregatorOtp";
    public static final String ORDER_ID = "aggregatorOrderId";
    static final String ZOMATO = "Zomato";
    static final String SWIGGY = "Swiggy";

    public final String name;
    /** Never null; empty when the order has no OTP. */
    public final String otp;
    /** Never null; empty when the order has no channel order id. */
    public final String orderId;

    private AggregatorPrintInfo(String name, String otp, String orderId) {
        this.name = name;
        this.otp = otp;
        this.orderId = orderId;
    }

    /**
     * The aggregator values for {@code order}, or null when the outlet is not Indian, the order is not an
     * UrbanPiper Zomato / Swiggy order, or it has neither an OTP nor an order id.
     */
    public static AggregatorPrintInfo of(JsonObject order, String country) {
        if (order == null || country == null || !"IN".equalsIgnoreCase(country.trim())) return null;
        JsonObject d = sourceDetail(order.get("orderSourceDetail"));
        if (d == null) return null;
        if (!"URBANPIPER".equalsIgnoreCase(trim(Json.str(d, "serviceProvider")))) return null;
        String channel = trim(Json.str(d, "channel"));
        String name;
        String otp;
        if ("ZOMATO".equalsIgnoreCase(channel)) {
            name = ZOMATO;
            otp = trim(Json.str(d, "riderOtp"));
        } else if ("SWIGGY".equalsIgnoreCase(channel)) {
            name = SWIGGY;
            // Swiggy has no rider OTP; its order_otp (orderOtp) is a customer-side code and is never printed
            // (user 2026-11-16). Swiggy prints the order id + its QR only.
            otp = "";
        } else {
            return null;
        }
        String id = trim(Json.str(d, "channelOrderId"));
        if (id.isEmpty()) id = trim(Json.str(d, "orderSourceNo"));
        if (otp.isEmpty() && id.isEmpty()) return null;
        return new AggregatorPrintInfo(name, otp, id);
    }

    /**
     * Adds the derived aggregator fields to {@code target} (a copy of {@code order}) unless the order already
     * carries a non-empty {@code aggregatorOtp} / {@code aggregatorOrderId} (app-provided values win). Adds nothing
     * when {@link #of} is null, so other payloads are unchanged.
     */
    public static void apply(JsonObject order, JsonObject target, String country) {
        if (order == null || target == null) return;
        if (!trim(Json.str(order, OTP)).isEmpty() || !trim(Json.str(order, ORDER_ID)).isEmpty()) return;
        AggregatorPrintInfo info = of(order, country);
        if (info == null) return;
        if (trim(Json.str(order, NAME)).isEmpty()) target.addProperty(NAME, info.name);
        if (!info.otp.isEmpty()) target.addProperty(OTP, info.otp);
        if (!info.orderId.isEmpty()) target.addProperty(ORDER_ID, info.orderId);
    }

    /** orderSourceDetail as an object: an object as-is, a JSON string parsed; anything else (or bad JSON) null. */
    static JsonObject sourceDetail(JsonElement e) {
        if (e == null || e.isJsonNull()) return null;
        if (e.isJsonObject()) return e.getAsJsonObject();
        if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) return Json.parseObject(e.getAsString());
        return null;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
