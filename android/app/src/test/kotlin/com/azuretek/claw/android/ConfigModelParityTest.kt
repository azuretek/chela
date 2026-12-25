package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gateway list's rules against core/fixtures/config-model.json, the golden cases
 * core/test/fixtures.test.js asserts on core/config-model.js and
 * ConfigModelParityTests.swift asserts on the iPhone's port.
 */
class ConfigModelParityTest {
    private val fixture = JSONObject(File("../../core", "fixtures/config-model.json").readText())

    private fun gateways(o: JSONObject): List<Gateway> {
        val list = o.getJSONArray("gateways")
        return (0 until list.length()).map { Gateway.fromJson(list.getJSONObject(it)) }
    }

    private fun certs(o: JSONObject): Map<String, String> {
        val c = o.optJSONObject("trustedCerts") ?: return emptyMap()
        return c.keys().asSequence().associateWith { c.getString(it) }
    }

    @Test
    fun blankReproducesEveryFixture() {
        val cases = fixture.getJSONArray("blank")
        assertTrue("expected blank cases", cases.length() > 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val ids = c.getJSONArray("ids")
            var next = 0
            val suggested = c.getJSONArray("suggested").let { s -> (0 until s.length()).map { s.getJSONObject(it).getString("label") to s.getJSONObject(it).getString("url") } }
            val config = Config.blank(suggested) { ids.getString(next++) }
            val expect = c.getJSONObject("expect")
            assertEquals(name, gateways(expect), config.gateways)
            assertNull(name, config.activeGatewayId)
            assertEquals(name, certs(expect), config.trustedCerts)
            val flags = c.getJSONObject("flags")
            for (key in flags.keys()) {
                when (key) {
                    "promptMetadata" -> assertEquals(name, flags.getBoolean(key), config.promptMetadata)
                    "autoUpdate" -> assertEquals(name, flags.getBoolean(key), config.autoUpdate)
                    else -> throw AssertionError("$name: the fixture checks $key, which this port does not model")
                }
            }
            val stored = config.toJson()
            val absent = c.getJSONArray("absent")
            for (j in 0 until absent.length()) assertFalse(name + ": " + absent.getString(j) + " is in a config that was not given one", stored.has(absent.getString(j)))
        }
    }

    @Test
    fun theModelReproducesEveryFixture() {
        val cases = fixture.getJSONArray("cases")
        assertTrue("expected op cases", cases.length() >= 10)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val seed = c.getJSONObject("seed")
            var config = Config(gateways(seed), seed.optString("activeGatewayId").takeUnless { seed.isNull("activeGatewayId") }, certs(seed), promptMetadata = false, autoUpdate = true)
            val ops = c.getJSONArray("ops")
            for (j in 0 until ops.length()) {
                val op = ops.getJSONObject(j)
                config = when (op.getString("op")) {
                    "add" -> ConfigModel.add(config, op.getString("label"), op.getString("url"), op.getString("id")).first
                    "update" -> op.getJSONObject("patch").let { p ->
                        ConfigModel.update(config, op.getString("id"), p.optString("label").takeIf { p.has("label") }, p.optString("url").takeIf { p.has("url") })
                    }
                    "remove" -> ConfigModel.remove(config, op.getString("id"))
                    "active" -> ConfigModel.setActive(config, op.getString("id"))
                    "trustCert" -> ConfigModel.trustCert(config, op.getString("host"), op.getString("fingerprint"))
                    else -> throw AssertionError(name + ": unknown op " + op.getString("op"))
                }
            }
            val expect = c.getJSONObject("expect")
            assertEquals("$name: the gateways", gateways(expect), config.gateways)
            assertEquals("$name: the active pointer", expect.optString("activeGatewayId").takeUnless { expect.isNull("activeGatewayId") }, config.activeGatewayId)
            assertEquals("$name: the pins", certs(expect), config.trustedCerts)
            assertEquals("$name: the pointer names what is active", config.activeGatewayId, ConfigModel.active(config)?.id)
            // And the stored form reads back as the same config, which is the store's half.
            assertEquals("$name: the stored form", config, Config.fromJson(JSONObject(config.toJson().toString())))
        }
    }

    @Test
    fun anAddressIsParsedTheWayThePhoneParsesIt() {
        assertEquals("https://home.example.ts.net", Gateway.parse("  home.example.ts.net ", "x")!!.url)
        assertEquals("home.example.ts.net", Gateway.parse("home.example.ts.net", "x")!!.label)
        assertEquals("http://127.0.0.1:18789", Gateway.parse("http://127.0.0.1:18789", "x")!!.url)
        assertNull("a scheme this app cannot load", Gateway.parse("ftp://host.example", "x"))
        assertNull("nothing typed", Gateway.parse("   ", "x"))
        assertNull("no host", Gateway.parse("https://", "x"))
    }
}
