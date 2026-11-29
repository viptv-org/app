package org.viptv.app.smartcast

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SsdpDiscoveryTest {
    @Test fun theSearchIsAMulticastDiscoverForTheTarget() {
        val message = String(ssdpSearch("urn:schemas-kinoma-com:device:shell:1"), Charsets.UTF_8)
        assertTrue(message.startsWith("M-SEARCH * HTTP/1.1\r\n"))
        assertTrue(message, message.contains("HOST: 239.255.255.250:1900\r\n"))
        assertTrue(message, message.contains("MAN: \"ssdp:discover\"\r\n"))
        assertTrue(message, message.contains("ST: urn:schemas-kinoma-com:device:shell:1\r\n"))
        assertTrue(message, message.contains("MX: 1\r\n"))
        assertTrue(message.endsWith("\r\n\r\n"))
    }

    @Test fun onlySuccessfulSsdpRepliesCount() {
        val reply = "HTTP/1.1 200 OK\r\n" +
            "CACHE-CONTROL: max-age=1800\r\n" +
            "LOCATION: http://192.168.1.20:7345/dd.xml\r\n" +
            "ST: urn:schemas-kinoma-com:device:shell:1\r\n" +
            "USN: uuid:abcd::urn:schemas-kinoma-com:device:shell:1\r\n\r\n"
        assertTrue(isSsdpResponse(reply))
        assertFalse(isSsdpResponse("HTTP/1.1 404 Not Found\r\nST: urn:schemas-kinoma-com:device:shell:1\r\n\r\n"))
        assertFalse(isSsdpResponse("HTTP/1.1 200 OK\r\nSERVER: something\r\n\r\n"))
        assertFalse(isSsdpResponse("garbage"))
    }
}
