package com.magilhub.printnats.desktop.lan;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DesktopLanServerTest {

    @Test
    public void windowsVirtualAdaptersAreSkippedByDisplayName() {
        assertTrue(DesktopLanServer.isVirtualAdapter("eth3", "VirtualBox Host-Only Ethernet Adapter"));
        assertTrue(DesktopLanServer.isVirtualAdapter("eth5", "Hyper-V Virtual Ethernet Adapter"));
        assertTrue(DesktopLanServer.isVirtualAdapter("eth7", "VMware Virtual Ethernet Adapter for VMnet8"));
        assertTrue(DesktopLanServer.isVirtualAdapter("eth9", "vEthernet (WSL)"));
        assertTrue(DesktopLanServer.isVirtualAdapter("net4", "TAP-Windows Adapter V9"));
    }

    @Test
    public void unixVirtualAdaptersAreSkippedByName() {
        assertTrue(DesktopLanServer.isVirtualAdapter("vboxnet0", "vboxnet0"));
        assertTrue(DesktopLanServer.isVirtualAdapter("docker0", "docker0"));
        assertTrue(DesktopLanServer.isVirtualAdapter("utun2", "utun2"));
    }

    @Test
    public void shopNetworkAdaptersAreKept() {
        assertFalse(DesktopLanServer.isVirtualAdapter("wlan0", "Intel(R) Wi-Fi 6 AX201 160MHz"));
        assertFalse(DesktopLanServer.isVirtualAdapter("eth2", "Realtek PCIe GbE Family Controller"));
        assertFalse(DesktopLanServer.isVirtualAdapter("en0", "en0"));
        assertFalse(DesktopLanServer.isVirtualAdapter(null, null));
    }
}
