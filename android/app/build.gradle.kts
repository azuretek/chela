// The app module: the Kotlin shell that hosts core's own pages in a WebView.
//
// core/ui, core/spec and core/fixtures are copied into the APK's assets from
// the repository rather than kept as a second copy in this tree, the way the
// iOS project copies core's directories into its bundle.
//
// The copied layout is core's OWN, deliberately: ui/ and spec/ stay siblings
// because core/ui/motion.js imports ../spec/tokens.json, and a flatter layout
// would break that import with no error anywhere, which is the class of fault
// this repository keeps paying for.

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.azuretek.claw.android"
    compileSdk = 35

    defaultConfig {
        // The applicationId is a Java package name, so it cannot carry the hyphen
        // the iOS bundle id uses (com.azuretek.claw-mobile). The spec owns this
        // value; this line is asserted against it rather than declaring it.
        applicationId = "com.azuretek.claw.android"
        minSdk = 26
        targetSdk = 35
        // The release pipeline passes both, derived from the one base in
        // package.json. The defaults below are the same next version a local
        // build reports, so the APK never carries a second, stale copy of it.
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "0.0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The copied core tree is an asset root, so ui/settings.html, spec/naming.json
    // and fixtures/ keep the layout they have in the repository.
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/coreAssets"))

    buildFeatures {
        buildConfig = true
    }

    // Firebase's client config carries an API key, so it is never committed (#205): the
    // release writes google-services.json from the CHELA_GOOGLE_SERVICES_JSON secret, and
    // the four values push needs become build settings here, so no Google Gradle plugin is
    // needed. A build without the file runs without push, and Settings says so.
    val firebase = firebaseClient(defaultConfig.applicationId ?: "")
    defaultConfig {
        buildConfigField("String", "FIREBASE_APP_ID", "\"" + firebase["appId"] + "\"")
        buildConfigField("String", "FIREBASE_API_KEY", "\"" + firebase["apiKey"] + "\"")
        buildConfigField("String", "FIREBASE_PROJECT_ID", "\"" + firebase["projectId"] + "\"")
        buildConfigField("String", "FIREBASE_SENDER_ID", "\"" + firebase["senderId"] + "\"")
    }

    signingConfigs {
        // The release keystore is a CI secret. Nothing here names a path: the
        // workflow writes the file and sets these variables, and a build with no
        // keystore produces an unsigned APK rather than failing to configure.
        create("release") {
            val storePath = System.getenv("CHELA_ANDROID_KEYSTORE")
            if (!storePath.isNullOrBlank()) {
                storeFile = file(storePath)
                storePassword = System.getenv("CHELA_ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("CHELA_ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("CHELA_ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (!System.getenv("CHELA_ANDROID_KEYSTORE").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

// The specs this client ships, named ONE BY ONE rather than copied wholesale.
//
// Both reasons are the inventory in core/test/specs.test.js doing its job: it
// asserts that each client bundles exactly what it says it does, and it reads THIS
// list as the Android side authority the way it reads mobile/project.yml for iOS.
// A blanket copy would ship specs this client never reads and would leave that
// assertion with nothing to hold.
val androidSpecs = listOf(
    "app-frame-inset.json", // the frame the page is clamped inside, installed at document start by AppFrameInset.kt
    "app-icons.json",  // the icon buckets, the auto choice and the colour per bucket, read by AppIcons.kt
    "app-settings-affordance.json", // the injected App settings control and its handoff, installed by AppSettingsAffordance.kt
    "attention.json", // the presence observer that tells Notifier which session is viewed, installed by GatewaySession
    "banner.json",     // the notice banner's controls, words and icons, handed to ui/banner.html and ui/sweep.html by BannerSpec.kt
    "bootstrap-health.json", // the crash-loop threshold and stages, read by BootstrapHealth.kt
    "client-identity.json", // the identity script, installed at document start by ClientIdentity.kt
    "client-support.json", // the update prompt's page script, rule and words, read by ClientSupport.kt
    "connection.json", // the connection phases, the pending row's copy and the error hints, read by Connection.kt
    "device-identity.json", // the device keypair's seed and capture scripts, installed by GatewaySession
    "feed.json",       // the releases feed path and the release notes path, read by Releases.kt
    "gateway-identity.json", // what identifies an OpenClaw gateway, read by GatewayIdentity.kt before a load
    "issue-report.json", // the issue report's allowlist, redaction rules, cap and queue bound, read by IssueReport.kt
    "login-gate-connect.json", // the login gate's watcher and its deadlines, read by LoginGateConnect.kt
    "naming.json",     // the product name, read at runtime by Naming.kt
    "notices.json",    // the notice tones and their rank, read by NoticeStore in Notices.kt
    "native-control-auth.json", // the global the token is handed over on, read by NativeControlAuth.kt
    "outbox-reconcile.json", // the stuck-outbox reconcile, installed at document start by OutboxReconcile.kt
    "pairing.json",    // the pairing observer, its rules, cadence and copy, read by Pairing.kt
    "pairing-code.json", // the pairing code's format, refusals and copy, read by PairingCode.kt
    "progress.json",   // the loading bar's milestones and curve, read by Progress.kt for the cover
    "prompt-metadata.json", // the client-context hook and the block's rules, installed at document start by PromptMetadata.kt
    "quips.json",      // the lines the loading page rotates, read by Quips.kt for the cover
    "reconnect-resume-shim.json", // the chat.send marker shim, installed at document start by ReconnectResumeShim.kt
    "release.json",    // the Android release asset names and the tag prefix, read by Releases.kt
    "render-ready.json", // the paint probe and its backstop the cover waits on, read by RenderReady.kt
    "selection-menu.json", // the selection report that holds back the floating toolbar under the page's own, installed by GatewaySession
    "settings.json",   // the settings surface split, handed to the shared page by SettingsHost.kt
    "tokens.json",     // imported by ui/motion.js, so the page cannot paint without it
    "updates.json",    // the update actions the shared policy answers in, read by UpdatePolicy.kt
    "wake.json",       // the wake and reconnect rule, read by WakeRule.kt
)

// Copy the shared tree beside the app before the asset merger runs, so the APK
// carries the one owner of every page, spec and fixture rather than a copy that
// can drift.
val copyCore by tasks.registering(Copy::class) {
    from(rootProject.file("../core/ui")) { into("ui") }
    androidSpecs.forEach { name ->
        from(rootProject.file("../core/spec/$name")) { into("spec") }
    }
    // Every fixture, because they are the golden pairs the parity tests compare
    // against rather than content a client reads at runtime.
    from(rootProject.file("../core/fixtures")) { into("fixtures") }
    into(layout.buildDirectory.dir("generated/coreAssets"))
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { dependsOn(copyCore) }

// Every task with lint in its name reads the same copied assets, so every one
// waits for the copy. A name prefix is not enough, because AGP's generated lint
// model tasks are spelled differently, so the match is on the whole name, case
// insensitively.
tasks.matching { it.name.lowercase().contains("lint") }.configureEach { dependsOn(copyCore) }

// The app's entry in google-services.json, read from CHELA_GOOGLE_SERVICES_JSON (a path the
// release writes) or app/google-services.json (both outside the tree's history), or empty
// values when neither exists or the file has no entry for this application id.
fun firebaseClient(applicationId: String): Map<String, String> {
    val empty = mapOf("appId" to "", "apiKey" to "", "projectId" to "", "senderId" to "")
    val file = System.getenv("CHELA_GOOGLE_SERVICES_JSON")?.takeIf { it.isNotBlank() }?.let { file(it) } ?: file("google-services.json")
    if (!file.exists()) return empty
    @Suppress("UNCHECKED_CAST")
    val json = groovy.json.JsonSlurper().parse(file) as Map<String, Any?>
    @Suppress("UNCHECKED_CAST")
    val project = json["project_info"] as Map<String, Any?>
    @Suppress("UNCHECKED_CAST")
    val client = (json["client"] as List<Map<String, Any?>>).firstOrNull { c ->
        @Suppress("UNCHECKED_CAST")
        ((c["client_info"] as Map<String, Any?>)["android_client_info"] as Map<String, Any?>)["package_name"] == applicationId
    } ?: return empty
    @Suppress("UNCHECKED_CAST")
    val info = client["client_info"] as Map<String, Any?>
    @Suppress("UNCHECKED_CAST")
    val key = (client["api_key"] as List<Map<String, Any?>>).first()["current_key"] as String
    return mapOf(
        "appId" to info["mobilesdk_app_id"] as String,
        "apiKey" to key,
        "projectId" to project["project_id"] as String,
        "senderId" to project["project_number"] as String,
    )
}

dependencies {
    // Firebase Cloud Messaging gives the device the push token the relay sends to (#205).
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-messaging")
    // The web view host and its asset loader.
    implementation("androidx.webkit:webkit:1.12.1")

    testImplementation("junit:junit:4.13.2")
    // The JVM unit tests run against android.jar's stubs, whose org.json throws;
    // the parity test reads the shared fixtures, so it needs the real one.
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
}
