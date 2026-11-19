package com.magilhub.printnats.desktop.render.legacy.framework.ConnectionUtils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * MerchantApp Release-38 PrintUtil.isBracketedTotal: the loyalty redemption (totals code 10) and any negative total
 * print as "($x.xx)" from the absolute value. The tablet stores code 10 positive; code 9 (Card Processing Fee) is a
 * charge and never bracketed. Text that already arrives bracketed is not bracketed again.
 * The Android copy (android/.../legacy/.../PrintUtil.java) carries the same helpers.
 */
public class PrintUtilBracketedTotalTest {

    @Test
    public void code10AndNegativeValuesAreBracketed() {
        assertTrue("tablet code 10, positive", PrintUtil.isBracketedTotal("10", "2.00"));
        assertTrue("server code 10.0, negative", PrintUtil.isBracketedTotal("10.0", "-2.00"));
        assertTrue("any negative row", PrintUtil.isBracketedTotal("7.0", "-0.03"));
        assertTrue("negative, no code", PrintUtil.isBracketedTotal(null, "-1"));
    }

    @Test
    public void chargesAreNotBracketed() {
        assertFalse("Card Processing Fee (code 9) is a charge", PrintUtil.isBracketedTotal("9.0", "0.47"));
        assertFalse(PrintUtil.isBracketedTotal("9", "0.47"));
        assertFalse(PrintUtil.isBracketedTotal("2.0", "1.65"));
        assertFalse("pre-formatted offer text is not a negative number", PrintUtil.isBracketedTotal("6.0", "($2.02)"));
        assertFalse(PrintUtil.isBracketedTotal(null, null));
        assertFalse(PrintUtil.isBracketedTotal("x", ""));
    }

    @Test
    public void formatsAbsoluteValueWithCurrencyInsideBrackets() {
        assertEquals("($2.00)", PrintUtil.formatBracketedTotalValue("2", "$"));
        assertEquals("($0.03)", PrintUtil.formatBracketedTotalValue("-0.03", "$"));
        assertEquals("(Rs.12.50)", PrintUtil.formatBracketedTotalValue(" -12.5 ", "Rs."));
        assertEquals("text receipt from JSON prints no symbol", "(1.00)", PrintUtil.formatBracketedTotalValue("-1.00", ""));
        assertEquals("null value → 0.00, like Release-38", "($0.00)", PrintUtil.formatBracketedTotalValue(null, "$"));
    }

    @Test
    public void alreadyBracketedTextIsNotBracketedTwice() {
        assertEquals("($12.00)", PrintUtil.formatBracketedTotalValue("($12.00)", "$"));
        assertEquals("(₹12.00)", PrintUtil.formatBracketedTotalValue(" (₹12.00) ", "₹"));
        assertEquals("other text: brackets, leading minus dropped", "($12.00)", PrintUtil.formatBracketedTotalValue("-$12.00", "$"));
        assertEquals("($12.00)", PrintUtil.formatBracketedTotalValue("$-12.00", "$"));
    }
}
