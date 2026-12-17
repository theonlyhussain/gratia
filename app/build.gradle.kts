plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("org.jetbrains.kotlin.plugin.serialization") version "1.9.22"
}

import java.util.Properties
import java.io.FileInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element

android {
    namespace = "com.gratia.music"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.gratia.music"
        minSdk = 26
        targetSdk = 35
        versionCode = 19
        versionName = "2.4.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    val keystorePropertiesFile = rootProject.file("keystore.properties")
    val keystoreProperties = Properties()
    if (keystorePropertiesFile.exists()) {
        keystoreProperties.load(FileInputStream(keystorePropertiesFile))
    }

    signingConfigs {
        create("release") {
            if (keystorePropertiesFile.exists()) {
                storeFile = file(keystoreProperties["storeFile"] as String)
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            // Robolectric needs the merged manifest/resources to host the
            // Compose test activity and real text layout on the JVM.
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "1536m"
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    applicationVariants.all {
        val variant = this
        variant.outputs.all {
            val outputImpl = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            val flavor = variant.name
            val version = variant.versionName
            outputImpl.outputFileName = "Gratia.apk"
        }
    }
}

val newPipeExtractorRaw: Configuration by configurations.creating {
    isTransitive = false
    isCanBeConsumed = false
}
dependencies {
    newPipeExtractorRaw("com.github.TeamNewPipe:NewPipeExtractor:v0.26.3")
}
dependencies {
    // Compose BOM
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    // Compose
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.animation:animation")

    // Activity & Lifecycle
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    // Navigation
    implementation("androidx.navigation:navigation-compose:2.8.5")

    // Room
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // Media3 / ExoPlayer
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.mediarouter:mediarouter:1.7.0")

    // Coil for image loading
    implementation("io.coil-kt:coil-compose:2.7.0")

    // Google Fonts
    implementation("androidx.compose.ui:ui-text-google-fonts")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Networking (OkHttp)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Palette — color extraction from cover art
    implementation("androidx.palette:palette-ktx:1.0.0")

    // DataStore — for user preferences (profile)
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Core KTX
    implementation("androidx.core:core-ktx:1.15.0")

    // Splash Screen
    implementation("androidx.core:core-splashscreen:1.0.1")

    // Drag-to-reorder for lists
    implementation("org.burnoutcrew.composereorderable:reorderable:0.9.6")

    // Jetpack Glance (Widgets)
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance-material3:1.1.1")

    // WorkManager (Background Sync)
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // Haze for UI blur effects
    implementation("dev.chrisbanes.haze:haze:1.3.1")
    implementation("dev.chrisbanes.haze:haze-materials:1.3.1")

    // Debug tools
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // Testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")

    // Ktor + kotlinx.serialization
    implementation("io.ktor:ktor-client-core:3.0.3")
    implementation("io.ktor:ktor-client-okhttp:3.0.3")
    implementation("io.ktor:ktor-client-content-negotiation:3.0.3")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.0.3")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // NewPipeExtractor & Stream resolution
    // Packaged whole. A previous build stripped the extractor's `utils.Utils`
    // class from the jar — which every extraction-failsafe call hits with
    // NoClassDefFoundError at runtime, silently disabling the last-resort
    // path the resolver falls back to when every InnerTube client refuses.
    implementation(files(newPipeExtractorRaw))
    implementation("com.github.TeamNewPipe:nanojson:e9d656ddb49a412a5a0a5d5ef20ca7ef09549996")
    implementation("org.jsoup:jsoup:1.22.2")
    implementation("com.google.code.findbugs:jsr305:3.0.2")
    implementation("com.google.protobuf:protobuf-javalite:4.35.0")
    implementation("org.mozilla:rhino:1.8.1")
    implementation("org.mozilla:rhino-engine:1.8.1")
}

abstract class GenerateOpenSourceLicensesTask : DefaultTask() {

    @get:Input
    abstract val componentEntries: ListProperty<String>

    @get:Input
    abstract val gradleCachePath: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val outDir = outputDir.get().asFile
        outDir.mkdirs()

        val cacheRoot = File(gradleCachePath.get(), "modules-2/files-2.1")
        val pomByCoord = HashMap<String, PomMeta>()
        val parentRefByCoord = HashMap<String, String>()
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", false)
        }
        val docBuilder = factory.newDocumentBuilder()

        fun findLocalPom(group: String, artifact: String, version: String): File? {
            val verDir = File(File(File(cacheRoot, group), artifact), version)
            if (!verDir.isDirectory) return null
            return verDir.listFiles()?.firstNotNullOfOrNull { hashDir ->
                if (!hashDir.isDirectory) null
                else hashDir.listFiles()?.firstOrNull { f -> f.isFile && f.name.endsWith(".pom") }
            }
        }

        fun loadPom(group: String, artifact: String, version: String, depth: Int = 0) {
            if (depth > 4) return
            val coord = "$group:$artifact:$version"
            if (coord in pomByCoord) return
            val pomFile = findLocalPom(group, artifact, version)
            if (pomFile == null) {
                pomByCoord[coord] = PomMeta(null, null, null, null)
                return
            }
            runCatching {
                val doc = docBuilder.parse(pomFile)
                doc.documentElement.normalize()
                val root = doc.documentElement
                val parentEl = directChild(root, "parent")
                val parentGroup = childText(parentEl, "groupId")
                val parentArtifact = childText(parentEl, "artifactId")
                val parentVersion = childText(parentEl, "version")

                val name = childText(root, "name")
                val url = childText(root, "url")
                    ?: childText(directChild(root, "scm"), "url")
                    ?: childText(directChild(root, "organization"), "url")
                val licensesEl = directChild(root, "licenses")
                val firstLic = directChild(licensesEl, "license")
                val licName = childText(firstLic, "name")
                val licUrl = childText(firstLic, "url")
                pomByCoord[coord] = PomMeta(name = name, url = url, licenseName = licName, licenseUrl = licUrl)
                if (!parentGroup.isNullOrBlank() && !parentArtifact.isNullOrBlank() && !parentVersion.isNullOrBlank()) {
                    parentRefByCoord[coord] = "$parentGroup:$parentArtifact:$parentVersion"
                    loadPom(parentGroup, parentArtifact, parentVersion, depth + 1)
                }
            }.onFailure {
                pomByCoord[coord] = PomMeta(null, null, null, null)
            }
        }

        fun findMeta(group: String, artifact: String, version: String): PomMeta? {
            loadPom(group, artifact, version)
            var cur: String? = "$group:$artifact:$version"
            var bestName: String? = null
            var bestUrl: String? = null
            var bestLicName: String? = null
            var bestLicUrl: String? = null
            val visited = HashSet<String>()
            while (cur != null && visited.add(cur)) {
                val meta = pomByCoord[cur]
                if (meta != null) {
                    if (bestName == null) bestName = meta.name
                    if (bestUrl == null) bestUrl = meta.url
                    if (bestLicName == null) bestLicName = meta.licenseName
                    if (bestLicUrl == null) bestLicUrl = meta.licenseUrl
                }
                cur = parentRefByCoord[cur]
            }
            return if (bestName != null || bestUrl != null || bestLicName != null) {
                PomMeta(bestName, bestUrl, bestLicName, bestLicUrl)
            } else null
        }

        val integratedRecords = listOf(
            LicenseRecord(
                group = "io.github.kyant0",
                artifact = "backdrop",
                version = "2.0.2 (adapted)",
                name = "Kyant0 AndroidLiquidGlass (Backdrop)",
                projectUrl = "https://github.com/Kyant0/AndroidLiquidGlass",
                licenseName = "Apache License 2.0",
                licenseUrl = "https://www.apache.org/licenses/LICENSE-2.0.txt",
            ),
            LicenseRecord(
                group = "com.github.QWEA0",
                artifact = "liquidglass",
                version = "2.0.11 (reference)",
                name = "QWEA0 LiquidGlass Android (Design & Fallback Concepts)",
                projectUrl = "https://github.com/QWEA0/Liquid-Glass-Android",
                licenseName = "MIT License",
                licenseUrl = "https://opensource.org/licenses/MIT",
            ),
        )

        val entries = (componentEntries.get()
            .distinct()
            .sorted()
            .mapNotNull { coord ->
                val parts = coord.split(':')
                if (parts.size < 3) return@mapNotNull null
                val group = parts[0]
                val artifact = parts[1]
                val version = parts.drop(2).joinToString(":")
                val meta = findMeta(group, artifact, version)
                val displayName = meta?.name?.takeIf { it.isNotBlank() && !it.startsWith("$") }
                    ?: artifact.replace('-', ' ').split(' ')
                        .joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercaseChar() } }
                val projectUrl = meta?.url?.takeIf { it.startsWith("http") }
                    ?: fallbackProjectUrl(group, artifact)
                val (licName, licUrl) = resolveLicense(
                    group = group,
                    artifact = artifact,
                    rawName = meta?.licenseName,
                    rawUrl = meta?.licenseUrl,
                )
                LicenseRecord(
                    group = group,
                    artifact = artifact,
                    version = version,
                    name = displayName,
                    projectUrl = projectUrl,
                    licenseName = licName,
                    licenseUrl = licUrl,
                )
            } + integratedRecords)
            .distinctBy { "${it.group}:${it.artifact}" }
            .sortedBy { it.name.lowercase() }

        val jsonBuilder = StringBuilder("[\n")
        entries.forEachIndexed { idx, rec ->
            jsonBuilder.append("  {")
                .append("\"id\":\"").append(escapeJson("${rec.group}:${rec.artifact}")).append("\",")
                .append("\"group\":\"").append(escapeJson(rec.group)).append("\",")
                .append("\"artifact\":\"").append(escapeJson(rec.artifact)).append("\",")
                .append("\"version\":\"").append(escapeJson(rec.version)).append("\",")
                .append("\"name\":\"").append(escapeJson(rec.name)).append("\",")
                .append("\"projectUrl\":\"").append(escapeJson(rec.projectUrl)).append("\",")
                .append("\"licenseName\":\"").append(escapeJson(rec.licenseName)).append("\",")
                .append("\"licenseUrl\":\"").append(escapeJson(rec.licenseUrl)).append("\"")
                .append("}")
            if (idx < entries.lastIndex) jsonBuilder.append(",")
            jsonBuilder.append("\n")
        }
        jsonBuilder.append("]\n")
        File(outDir, "open_source_licenses.json").writeText(jsonBuilder.toString(), Charsets.UTF_8)
    }

    private data class PomMeta(
        val name: String?,
        val url: String?,
        val licenseName: String?,
        val licenseUrl: String?,
    )

    private data class LicenseRecord(
        val group: String,
        val artifact: String,
        val version: String,
        val name: String,
        val projectUrl: String,
        val licenseName: String,
        val licenseUrl: String,
    )

    private fun directChild(parent: Element?, tag: String): Element? {
        if (parent == null) return null
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val n = children.item(i)
            if (n is Element && n.tagName == tag) return n
        }
        return null
    }

    private fun childText(parent: Element?, tag: String): String? =
        directChild(parent, tag)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

    private fun fallbackProjectUrl(group: String, artifact: String): String = when {
        group.startsWith("androidx.") -> "https://developer.android.com/jetpack/androidx/releases"
        group.startsWith("org.jetbrains.kotlin") -> "https://kotlinlang.org"
        group.startsWith("org.jetbrains.compose") -> "https://www.jetbrains.com/lp/compose-multiplatform/"
        group == "io.ktor" -> "https://ktor.io"
        group == "io.coil-kt" -> "https://coil-kt.github.io/coil/"
        group == "com.squareup.okhttp3" -> "https://square.github.io/okhttp/"
        group == "com.squareup.okio" -> "https://square.github.io/okio/"
        group == "com.github.TeamNewPipe" -> "https://github.com/TeamNewPipe/$artifact"
        group == "org.jsoup" -> "https://jsoup.org"
        group == "org.mozilla" -> "https://github.com/mozilla/rhino"
        group == "com.google.protobuf" -> "https://protobuf.dev"
        group == "dev.chrisbanes.haze" -> "https://chrisbanes.github.io/haze/"
        group == "org.burnoutcrew.composereorderable" -> "https://github.com/aclassen/ComposeReorderable"
        else -> "https://central.sonatype.com/artifact/$group/$artifact"
    }

    private fun resolveLicense(
        group: String,
        artifact: String,
        rawName: String?,
        rawUrl: String?,
    ): Pair<String, String> {
        val raw = rawName.orEmpty().lowercase()
        val u = rawUrl.orEmpty().lowercase()
        return when {
            "gpl" in raw && "3" in raw || "gpl-3" in u || "gplv3" in u ->
                "GNU General Public License v3.0" to (rawUrl?.ifBlank { null } ?: "https://www.gnu.org/licenses/gpl-3.0.txt")
            "lgpl" in raw ->
                (rawName ?: "GNU Lesser General Public License") to (rawUrl?.ifBlank { null } ?: "https://www.gnu.org/licenses/lgpl-3.0.txt")
            "mpl" in raw || "mozilla public" in raw || "mpl/2.0" in u ->
                "Mozilla Public License 2.0" to (rawUrl?.ifBlank { null } ?: "https://www.mozilla.org/en-US/MPL/2.0/")
            "mit" in raw || "opensource.org/licenses/mit" in u ->
                "MIT License" to (rawUrl?.ifBlank { null } ?: "https://opensource.org/licenses/MIT")
            "bsd" in raw || "bsd-3" in u || "bsd-license" in u ->
                "BSD 3-Clause License" to (rawUrl?.ifBlank { null } ?: "https://opensource.org/licenses/BSD-3-Clause")
            "unlicense" in raw || "public domain" in raw || "cc0" in raw || group == "com.github.TeamNewPipe" && artifact == "nanojson" ->
                "The Unlicense" to (rawUrl?.ifBlank { null } ?: "https://unlicense.org/")
            "apache" in raw || "apache.org/licenses" in u ->
                "Apache License 2.0" to (rawUrl?.ifBlank { null } ?: "https://www.apache.org/licenses/LICENSE-2.0.txt")
            group.startsWith("androidx.") || group.startsWith("com.google.") ||
                group.startsWith("org.jetbrains.") || group.startsWith("io.ktor") ||
                group.startsWith("io.coil-kt") || group.startsWith("com.squareup.") ||
                group.startsWith("dev.chrisbanes.") || group.startsWith("org.burnoutcrew.") ->
                "Apache License 2.0" to (rawUrl?.ifBlank { null } ?: "https://www.apache.org/licenses/LICENSE-2.0.txt")
            group == "com.github.TeamNewPipe" && artifact == "NewPipeExtractor" ->
                "GNU General Public License v3.0" to "https://www.gnu.org/licenses/gpl-3.0.txt"
            group == "org.jsoup" ->
                "MIT License" to "https://jsoup.org/license"
            group == "org.mozilla" ->
                "Mozilla Public License 2.0" to "https://www.mozilla.org/en-US/MPL/2.0/"
            else ->
                (rawName?.ifBlank { null } ?: "See Component License") to (rawUrl?.ifBlank { null } ?: fallbackProjectUrl(group, artifact))
        }
    }

    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "")
            .replace("\n", "\\n")
}

val generateOpenSourceLicenses = tasks.register<GenerateOpenSourceLicensesTask>("generateOpenSourceLicenses") {
    val runtimeArtifacts = configurations.getByName("releaseRuntimeClasspath").incoming.artifactView { }.artifacts.resolvedArtifacts
    val newPipeArtifacts = configurations.getByName("newPipeExtractorRaw").incoming.artifactView { }.artifacts.resolvedArtifacts
    val combinedCoords = runtimeArtifacts.zip(newPipeArtifacts) { rSet, npSet ->
        (rSet + npSet).mapNotNull { art: ResolvedArtifactResult ->
            val modId = art.id.componentIdentifier as? ModuleComponentIdentifier
            if (modId != null && modId.group.isNotBlank() && modId.module.isNotBlank()) {
                "${modId.group}:${modId.module}:${modId.version}"
            } else null
        }.distinct()
    }
    componentEntries.set(combinedCoords)
    gradleCachePath.set(gradle.gradleUserHomeDir.resolve("caches").absolutePath)
    outputDir.set(layout.buildDirectory.dir("generated/licensesAssets"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(
            generateOpenSourceLicenses,
            GenerateOpenSourceLicensesTask::outputDir
        )
    }
}
