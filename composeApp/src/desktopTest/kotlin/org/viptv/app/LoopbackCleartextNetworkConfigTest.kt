package org.viptv.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import org.w3c.dom.Element

class LoopbackCleartextNetworkConfigTest {
    private val sources = File("../androidApp/src")
    private val androidNs = "http://schemas.android.com/apk/res/android"

    @Test
    fun everyVariantPermitsLoopbackCleartextForTheTorrentRuntime() {
        val manifests = sources.listFiles().orEmpty()
            .map { File(it, "AndroidManifest.xml") }
            .filter(File::isFile)
            .associateBy { it.parentFile.name }
        val main = manifests["main"]?.let(::application) ?: fail("missing main manifest under ${sources.absolutePath}")
        assertTrue("debug" in manifests, "expected the debug/qa manifest among ${manifests.keys}")

        val blocked = manifests.mapNotNull { (set, file) ->
            val app = application(file)
            val config = app.androidAttr("networkSecurityConfig") ?: main.androidAttr("networkSecurityConfig")
            val permitted = if (config != null) {
                nscPermitsCleartext(resolveXml(config), LOOPBACK)
            } else {
                (app.androidAttr("usesCleartextTraffic") ?: main.androidAttr("usesCleartextTraffic")) == "true"
            }
            set.takeUnless { permitted }?.let { "$it (${config ?: "usesCleartextTraffic"})" }
        }
        assertTrue(blocked.isEmpty(), "cleartext to $LOOPBACK is blocked in: $blocked")
    }

    @Test
    fun resolverSeesALoopbackBlockInsideAMixedDomainConfig() {
        val file = File.createTempFile("nsc", ".xml").apply {
            deleteOnExit()
            writeText(
                """
                <network-security-config>
                 <base-config cleartextTrafficPermitted="true" />
                 <domain-config cleartextTrafficPermitted="false">
                  <domain includeSubdomains="false">127.0.0.1</domain>
                  <domain includeSubdomains="false">viptv.local.test</domain>
                 </domain-config>
                </network-security-config>
                """.trimIndent(),
            )
        }
        assertTrue(!nscPermitsCleartext(file, LOOPBACK))
        assertTrue(nscPermitsCleartext(file, "example.test"))
    }

    private fun application(manifest: File): Element =
        parse(manifest).getElementsByTagName("application").item(0) as? Element
            ?: fail("no <application> in $manifest")

    private fun Element.androidAttr(name: String): String? =
        getAttributeNS(androidNs, name).takeIf(String::isNotEmpty)

    private fun resolveXml(reference: String): File {
        val name = reference.removePrefix("@xml/")
        return sources.listFiles().orEmpty()
            .map { File(it, "res/xml/$name.xml") }
            .firstOrNull(File::isFile)
            ?: fail("no res/xml/$name.xml under ${sources.absolutePath}")
    }

    private fun nscPermitsCleartext(file: File, host: String): Boolean {
        val root = parse(file).documentElement
        val base = root.children("base-config").firstOrNull()?.getAttribute("cleartextTrafficPermitted")
        val match = root.domainConfigs()
            .flatMap { config ->
                config.children("domain").mapNotNull { domain ->
                    val name = domain.textContent.trim()
                    val subdomains = domain.getAttribute("includeSubdomains") == "true"
                    when {
                        name == host -> config to (name.length + 1)
                        subdomains && host.endsWith(".$name") -> config to name.length
                        else -> null
                    }
                }
            }
            .maxByOrNull { it.second }
            ?.first
        val inherited = generateSequence(match) { it.parentNode as? Element }
            .takeWhile { it.tagName == "domain-config" }
            .map { it.getAttribute("cleartextTrafficPermitted") }
            .firstOrNull(String::isNotEmpty)
        return (inherited ?: base?.takeIf(String::isNotEmpty) ?: "false") == "true"
    }

    private fun Element.domainConfigs(): List<Element> =
        children("domain-config").flatMap { listOf(it) + it.domainConfigs() }

    private fun Element.children(tag: String): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }.filter { it.tagName == tag }

    private fun parse(file: File) =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)

    private companion object {
        const val LOOPBACK = "127.0.0.1"
    }
}
