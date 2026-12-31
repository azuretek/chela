package com.azuretek.claw.android

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity with core/spec/naming.json, the one owner of the product name and of each
 * client's shorthand: the cases the iPhone's NamingParityTests asserts on Naming.swift
 * and Info.plist, asserted here on Naming.kt, the launcher label and the build's
 * application id.
 *
 * The reader is asserted against the file rather than against a literal, so a rename
 * that moved the spec and not the reader fails here, and so does a launcher label or an
 * application id that drifted from it: those two are the parts a person and the store
 * actually see, and they are the parts that cannot read the spec at runtime.
 */
class NamingParityTest {
    private val core = File("../../core")
    private val spec = JSONObject(File(core, "spec/naming.json").readText())
    private val android = spec.getJSONObject("clients").getJSONObject("android")

    @Test
    fun theProductNameMirrorsTheSpec() {
        val product = spec.getString("product")
        assertTrue("the spec names no product, so this test would prove nothing", product.isNotEmpty())
        assertEquals("Naming.product disagrees with core/spec/naming.json", product, Naming.product(spec))
        assertEquals("Naming.clientLabel is not the product and the shorthand", product + " (" + android.getString("shorthand") + ")", Naming.clientLabel(spec))
    }

    @Test
    fun theClientShorthandMirrorsTheSpec() {
        val shorthand = android.getString("shorthand")
        assertEquals("Naming.client disagrees with core/spec/naming.json", shorthand, Naming.client(spec))
        assertTrue(Naming.clientLabel(spec).endsWith("(nucleo-android)"))
        // The clients have to be tellable apart in one string, which is the reason the
        // shorthand exists rather than the product name.
        val clients = spec.getJSONObject("clients")
        for (other in listOf("desktop", "mobile")) assertNotEquals(clients.getJSONObject(other).getString("shorthand"), shorthand)
    }

    /** The label the launcher draws: the fallback string the manifest names must be the spec's product. */
    @Test
    fun theLauncherLabelMirrorsTheSpec() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue("the application label is not the product_name string", manifest.contains("android:label=\"@string/product_name\""))
        val strings = File("src/main/res/values/strings.xml").readText()
        val label = Regex("<string name=\"product_name\">([^<]*)</string>").find(strings)?.groupValues?.get(1)
        assertNotNull("strings.xml carries no product_name", label)
        assertEquals("the launcher label disagrees with core/spec/naming.json", spec.getString("product"), label)
    }

    /**
     * The Gradle project and the Application class take the accent-free form the spec
     * names, the same split the iPhone makes for its Xcode target: an identifier drops
     * the accent, and the launcher label above keeps it.
     */
    @Test
    fun theIdentifiersTakeTheAccentFreeName() {
        val ascii = spec.getString("ascii")
        assertNotEquals("the product carries its accent; only the identifier drops it", spec.getString("product"), ascii)
        val settings = File("../settings.gradle.kts").readText()
        assertTrue("settings.gradle.kts does not name the project " + ascii, settings.contains("rootProject.name = \"" + ascii + "\""))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue("the Application class is not " + ascii + "App", manifest.contains("android:name=\"." + ascii + "App\""))
    }

    /**
     * The application id is identity rather than naming: it does not follow the product
     * name, and a rename that moved it would orphan every install that updates in place.
     */
    @Test
    fun theApplicationIdComesFromTheSpecAndIsNotTheProductName() {
        val expected = android.getString("applicationId")
        assertEquals(expected, Naming.applicationId(spec))
        val gradle = File("build.gradle.kts").readText()
        assertTrue("build.gradle.kts does not declare the spec's application id", gradle.contains("applicationId = \"" + expected + "\""))
        assertEquals("the debug and release builds are the spec's id", expected, BuildConfig.APPLICATION_ID)
        assertNotEquals(spec.getString("product"), expected)
    }
}
