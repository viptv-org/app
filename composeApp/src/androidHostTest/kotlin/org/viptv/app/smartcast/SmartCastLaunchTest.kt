package org.viptv.app.smartcast

import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.viptv.engine.wire.VizioHttpMethod

class SmartCastLaunchTest {
    @Test fun theWebviewLaunchPlansTheVizioOsAppConfig() {
        val input = """{"host":"192.0.2.10","authToken":"token","appId":"3001","nameSpace":4,"message":"https://example.invalid/tv/?platform=vizio"}"""
        val planned = NativeSmartCast.planRequest("launchApp", input)
        assertTrue(planned.toString(), planned is VizioRequestResult.Ok)
        val request = (planned as VizioRequestResult.Ok).request
        assertEquals(VizioHttpMethod.PUT, request.method)
        assertEquals("https://192.0.2.10:7345/app/launch", request.url)
        val value = request.body.orEmpty().getValue("VALUE").jsonObject
        assertEquals("3001", value.getValue("APP_ID").jsonPrimitive.content)
        assertEquals(4, value.getValue("NAME_SPACE").jsonPrimitive.int)
        assertEquals("https://example.invalid/tv/?platform=vizio", value.getValue("MESSAGE").jsonPrimitive.content)
    }
}
