package com.azuretek.claw.android

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

/**
 * One gateway this device knows: an id the credentials are kept against, the name the
 * Settings row shows, and the address the app loads.
 *
 * The address is plain configuration and not a secret; the token and password belong
 * in the Keystore, which is [GatewayStore]'s other half.
 */
data class Gateway(val id: String, val label: String, val url: String) {
    companion object {
        /**
         * What someone typed, as a gateway this app can load, or null.
         *
         * The iPhone's Gateway.parse, rule for rule: a bare host is given https rather
         * than guessed down to http, and anything that is not http or https with a host
         * is refused, so a mistyped address can never be stored over one that works.
         */
        fun parse(raw: String, id: String): Gateway? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val candidate = if (trimmed.contains("://")) trimmed else "https://$trimmed"
            val uri = try { URI(candidate) } catch (e: Exception) { return null }
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host
            if (host.isNullOrEmpty()) return null
            return Gateway(id, host, candidate)
        }

        fun fromJson(o: JSONObject): Gateway = Gateway(o.getString("id"), o.optString("label"), o.getString("url"))
    }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("label", label).put("url", url)
}

/**
 * The whole stored config: the shape core/config-model.js and the iPhone's ConfigModel
 * share. Only the persistence is this client's ([GatewayStore]).
 *
 * `promptMetadata` is the Behaviour tab's switch, read by the client-context hook
 * ([PromptMetadata]); `autoUpdate` is carried because the shape is shared and this client
 * does not surface it (core/spec/settings.json says why), so a config written here stays
 * readable by the same rules as the other clients'.
 */
data class Config(
    val gateways: List<Gateway>,
    val activeGatewayId: String?,
    val trustedCerts: Map<String, String>,
    val promptMetadata: Boolean,
    val autoUpdate: Boolean,
) {
    companion object {
        /**
         * A fresh config, as a first run materialises it. The suggestions and the id
         * generator are the caller's, as on the JS side, so this carries no platform
         * default; a suggestion's label is kept exactly as given, an empty one included,
         * which is a distinction the shared model makes and the fixture pins.
         */
        fun blank(suggested: List<Pair<String, String>> = emptyList(), uuid: () -> String): Config = Config(
            gateways = suggested.mapNotNull { (label, url) -> Gateway.parse(url, uuid())?.copy(label = label) },
            activeGatewayId = null,
            trustedCerts = emptyMap(),
            promptMetadata = false,
            autoUpdate = true,
        )

        fun fromJson(o: JSONObject): Config {
            val list = o.optJSONArray("gateways") ?: JSONArray()
            val certs = o.optJSONObject("trustedCerts") ?: JSONObject()
            return Config(
                gateways = (0 until list.length()).map { Gateway.fromJson(list.getJSONObject(it)) },
                activeGatewayId = if (o.isNull("activeGatewayId")) null else o.optString("activeGatewayId").ifEmpty { null },
                trustedCerts = certs.keys().asSequence().associateWith { certs.getString(it) },
                promptMetadata = o.optBoolean("promptMetadata", false),
                autoUpdate = o.optBoolean("autoUpdate", true),
            )
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("gateways", JSONArray().also { a -> gateways.forEach { a.put(it.toJson()) } })
        .put("activeGatewayId", activeGatewayId ?: JSONObject.NULL)
        .put("trustedCerts", JSONObject(trustedCerts))
        .put("promptMetadata", promptMetadata)
        .put("autoUpdate", autoUpdate)
}

/**
 * The pure CRUD over a config, mirroring core/config-model.js case for case.
 *
 * No disk, no clock and no Android: every function takes a config and returns a new
 * one, and the id is the caller's, which is what makes every case in
 * core/fixtures/config-model.json reproducible. ConfigModelParityTest holds this port to
 * that file, the same one core/test/fixtures.test.js and ConfigModelParityTests.swift
 * assert.
 */
object ConfigModel {
    fun active(config: Config): Gateway? {
        val id = config.activeGatewayId ?: return null
        return config.gateways.firstOrNull { it.id == id }
    }

    /** A config with a new gateway appended, and the entry; an empty label falls back to the address. */
    fun add(config: Config, label: String, url: String, id: String): Pair<Config, Gateway> {
        val entry = Gateway(id, label.ifEmpty { url }, url)
        return config.copy(gateways = config.gateways + entry) to entry
    }

    /** A config with gateway [id] patched; a null field is left alone, and an unknown id changes nothing. */
    fun update(config: Config, id: String, label: String? = null, url: String? = null): Config =
        config.copy(
            gateways = config.gateways.map { g ->
                if (g.id != id) g else g.copy(label = label ?: g.label, url = url ?: g.url)
            },
        )

    /** A config with gateway [id] removed, and the active pointer cleared if it named that one. */
    fun remove(config: Config, id: String): Config = config.copy(
        gateways = config.gateways.filter { it.id != id },
        activeGatewayId = if (config.activeGatewayId == id) null else config.activeGatewayId,
    )

    /** Point the app at one of the gateways it already has; a gone one is not offered, so it changes nothing. */
    fun setActive(config: Config, id: String): Config =
        if (config.gateways.any { it.id == id }) config.copy(activeGatewayId = id) else config

    /** A config with [host] pinned to [fingerprint], replacing an earlier pin for that host only. */
    fun trustCert(config: Config, host: String, fingerprint: String): Config =
        config.copy(trustedCerts = config.trustedCerts + (host to fingerprint))
}
