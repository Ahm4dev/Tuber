package com.auditcafe.Tuber;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LinksTest {
    @Test
    public void theSiteIsToldWhetherThePhoneIsDark() {
        assertEquals(Links.LOOK_OF_PHONE, Links.look(null));
        assertEquals(Links.LOOK_DARK, Links.look("PREF=tz=Asia.Riyadh&f6=40000400"));
        assertEquals(Links.LOOK_LIGHT, Links.look("PREF=f6=80000"));
        assertEquals("f6=400", Links.settings(null, false, Links.LOOK_DARK));
        assertEquals("f6=40080000&al=en", Links.settings("PREF=al=en&f6=400", true, Links.LOOK_LIGHT));
        assertEquals("f6=40000100&al=en", Links.settings("PREF=al=en&f6=80500", true, Links.LOOK_OF_PHONE));
        assertFalse(Links.knowsLook(null, true));
        assertFalse(Links.knowsLook(null, false));
        assertFalse(Links.knowsLook("PREF=f6=0", true));
        assertTrue(Links.knowsLook("PREF=f6=0", false));
        assertTrue(Links.knowsLook("SID=a; PREF=tz=Asia.Riyadh&f6=40080000", true));
        assertFalse(Links.knowsLook("SID=a; PREF=tz=Asia.Riyadh&f6=40080000", false));
        assertTrue(Links.knowsLook("PREF=tz=Asia.Riyadh", false));
        assertEquals("f6=40000000", Links.settings(null, true));
        assertEquals("f6=0", Links.settings("", false));
        assertEquals("f6=40000000&tz=Asia.Riyadh", Links.settings("PREF=tz=Asia.Riyadh; VISITOR_INFO1_LIVE=x", true));
        assertEquals("f6=0&tz=Asia.Riyadh", Links.settings("YSC=1; PREF=f6=40000000&tz=Asia.Riyadh", false));
    }

    /** Above all the look that was chosen on the site: 80000 is light, 400 is dark. */
    @Test
    public void whatWasChosenOnTheSiteStays() {
        assertEquals("f6=40080000&al=en&f7=100", Links.settings("PREF=al=en&f6=80000&f7=100", true));
        assertEquals("f6=80000&al=en&f7=100", Links.settings("PREF=al=en&f6=40080000&f7=100", false));
        assertEquals("f6=400", Links.settings("SID=a; PREF=f6=40000400", false));
        assertEquals("f6=40000400", Links.settings("PREF=f6=40000400; NOTPREF=f6=1", true));
    }

    @Test
    public void nothingElseIsTakenForTheCookie() {
        assertEquals("f6=40000000", Links.settings("XPREF=f6=80000&al=en", true));
        assertEquals("f6=40000000&al=en", Links.settings("PREF=f6=broken&al=en", true));
        assertEquals("f6=40000000", Links.settings("PREF=", true));
    }
}
