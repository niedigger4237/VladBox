package io.nekohasekai.sagernet.fmt

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProfileJsonNamesTest {
    @Test fun exportRenamesReferencesNotCredentials() {
        val json = JSONObject("""{"outbounds":[{"type":"vless","tag":"proxy","server":"proxy","uuid":"proxy","detour":"g-1"},{"type":"socks","tag":"g-1"},{"type":"direct","tag":"direct"}],"dns":{"servers":[{"tag":"proxy","detour":"proxy"}],"final":"proxy"},"route":{"final":"proxy","rules":[{"type":"logical","rules":[{"outbound":"g-1"}]}],"rule_set":[{"download_detour":"proxy"}]}}""")
        val result = JSONObject(ProfileJsonNames.export(json.toString(), linkedMapOf("proxy" to "🇨🇭 Home", "g-1" to "Hop")))
        val node = result.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("🇨🇭 Home", node.getString("tag"))
        assertEquals("proxy", node.getString("server"))
        assertEquals("proxy", node.getString("uuid"))
        assertEquals("Hop", node.getString("detour"))
        assertEquals("🇨🇭 Home", result.getJSONObject("route").getString("final"))
        assertEquals("Hop", result.getJSONObject("route").getJSONArray("rules").getJSONObject(0).getJSONArray("rules").getJSONObject(0).getString("outbound"))
        assertEquals("proxy", result.getJSONObject("dns").getString("final"))
        assertEquals("🇨🇭 Home", result.getJSONObject("dns").getJSONArray("servers").getJSONObject(0).getString("detour"))
    }

    @Test fun namesAndEndpointMetadata() {
        val node = JSONObject("""{"type":"wireguard","tag":"proxy","name":"wg0","remarks":"VPN 🇨🇭","peers":[]}""")
        assertEquals("VPN 🇨🇭", ProfileJsonNames.importedName(node))
        assertEquals("wg0", ProfileJsonNames.cleanOutbound(node).getString("name"))
        assertFalse(ProfileJsonNames.cleanOutbound(node).has("remarks"))
        node.remove("remarks")
        assertEquals("Saved", ProfileJsonNames.importedName(node, file = "folder/Saved.JSON"))
        assertTrue(ProfileJsonNames.isEndpoint(node))
        assertEquals(1, ProfileJsonNames.proxies(JSONObject().put("endpoints", org.json.JSONArray().put(node))).size)
    }

    @Test fun decemberEndpointAndModernDnsReferencesPreserveOptions() {
        val config = JSONObject("""{
          "outbounds":[
            {"type":"tuic","tag":"g-1","server":"example.org","server_port":443,
             "udp_over_stream":true,"domain_resolver":{"server":"proxy"}}
          ],
          "endpoints":[
            {"type":"wireguard","tag":"proxy","name":"wg0","system":true,"detour":"g-1",
             "address":["10.0.0.2/32","fd00::2/128"],"private_key":"fixture",
             "peers":[{"address":"example.org","port":51820,"public_key":"fixture",
                       "allowed_ips":["0.0.0.0/0","::/0"],"reserved":[1,2,3]}],
             "amnezia":{"jc":4,"jmin":40,"jmax":70,"s3":14,"s4":32,
                        "h1":"100-110","h2":"200-210","h3":"300-310","h4":"400-410",
                        "i1":"<b 0x01>"}}
          ],
          "dns":{"servers":[{"type":"https","tag":"proxy","server":"example.org",
                            "detour":"proxy","domain_resolver":{"server":"bootstrap"}}],
                 "final":"proxy"},
          "route":{"final":"proxy","default_domain_resolver":{"server":"proxy"},
                   "rule_set":[{"type":"remote","tag":"fixture","format":"binary",
                                "url":"https://example.org/rules.srs","download_detour":"g-1"}]}
        }""")
        val originalEndpoint = config.getJSONArray("endpoints").getJSONObject(0)
        val originalOutbound = config.getJSONArray("outbounds").getJSONObject(0)
        val result = JSONObject(ProfileJsonNames.export(config.toString(), mapOf("proxy" to "AWG", "g-1" to "TUIC")))
        val endpoint = result.getJSONArray("endpoints").getJSONObject(0)
        val outbound = result.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("AWG", endpoint.getString("tag"))
        assertEquals("TUIC", endpoint.getString("detour"))
        assertEquals("wg0", endpoint.getString("name"))
        assertEquals("TUIC", outbound.getString("tag"))
        assertTrue(outbound.getBoolean("udp_over_stream"))
        assertFalse(outbound.has("udp_relay_mode"))
        val expectedEndpoint = JSONObject(originalEndpoint.toString()).put("tag", "AWG").put("detour", "TUIC")
        val expectedOutbound = JSONObject(originalOutbound.toString()).put("tag", "TUIC")
        assertTrue(expectedEndpoint.similar(ProfileJsonNames.cleanOutbound(endpoint)))
        assertTrue(expectedOutbound.similar(ProfileJsonNames.cleanOutbound(outbound)))
        assertEquals("AWG", ProfileJsonNames.importedName(endpoint, result))
        assertEquals("TUIC", ProfileJsonNames.importedName(outbound, result, single = false))
        val dns = result.getJSONObject("dns")
        val server = dns.getJSONArray("servers").getJSONObject(0)
        assertEquals("AWG", server.getString("detour"))
        assertEquals("proxy", server.getString("tag"))
        assertEquals("proxy", dns.getString("final"))
        assertEquals("bootstrap", server.getJSONObject("domain_resolver").getString("server"))
        val route = result.getJSONObject("route")
        assertEquals("AWG", route.getString("final"))
        assertEquals("proxy", route.getJSONObject("default_domain_resolver").getString("server"))
        assertEquals("TUIC", route.getJSONArray("rule_set").getJSONObject(0).getString("download_detour"))
        assertEquals(2, ProfileJsonNames.proxies(result).size)
    }

    @Test fun legacyGenericTagUsesFileOrAddress() {
        val node = JSONObject("""{"type":"vless","tag":"proxy","server":"2001:db8::1","server_port":443}""")
        assertEquals("My profile", ProfileJsonNames.importedName(node, file = "My profile.json"))
        assertEquals("[2001:db8::1]:443", ProfileJsonNames.importedName(node))
        node.put("tag", "🇨🇭 Zurich")
        assertEquals("🇨🇭 Zurich", ProfileJsonNames.importedName(node))
    }

    @Test fun duplicateNamesDoNotReplaceExistingTags() {
        val json = """{"outbounds":[{"type":"vless","tag":"proxy"},{"type":"socks","tag":"existing"},{"type":"direct","tag":"direct"}]}"""
        val result = JSONObject(ProfileJsonNames.export(json, mapOf("proxy" to "existing")))
        assertEquals("existing (2)", result.getJSONArray("outbounds").getJSONObject(0).getString("tag"))
        assertEquals("existing", result.getJSONArray("outbounds").getJSONObject(1).getString("tag"))
    }
}
