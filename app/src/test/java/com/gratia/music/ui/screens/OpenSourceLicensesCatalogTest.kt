package com.gratia.music.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OpenSourceLicensesCatalogTest {

    @Test
    fun `gratia application license remains GPL-3_0 distinct from third-party licenses`() {
        assertTrue(OpenSourceLicensesCatalog.GRATIA_LICENSE_NAME.contains("GPL-3.0"))
        assertTrue(OpenSourceLicensesCatalog.GRATIA_LICENSE_SUMMARY.contains("GNU General Public License"))
    }

    @Test
    fun `parseJson preserves genuine non-Apache licenses and sorts deterministically`() {
        val sampleJson = """
            [
              {"id":"org.jsoup:jsoup","group":"org.jsoup","artifact":"jsoup","version":"1.22.2","name":"jsoup Java HTML Parser","projectUrl":"https://jsoup.org/","licenseName":"MIT License","licenseUrl":"https://jsoup.org/license"},
              {"id":"org.mozilla:rhino","group":"org.mozilla","artifact":"rhino","version":"1.8.1","name":"rhino","projectUrl":"https://mozilla.github.io/rhino/","licenseName":"Mozilla Public License 2.0","licenseUrl":"http://www.mozilla.org/MPL/2.0/index.txt"},
              {"id":"com.github.TeamNewPipe:NewPipeExtractor","group":"com.github.TeamNewPipe","artifact":"NewPipeExtractor","version":"v0.26.3","name":"NewPipe Extractor","projectUrl":"https://github.com/TeamNewPipe/NewPipeExtractor","licenseName":"GNU General Public License v3.0","licenseUrl":"https://www.gnu.org/licenses/gpl-3.0.txt"},
              {"id":"com.google.protobuf:protobuf-javalite","group":"com.google.protobuf","artifact":"protobuf-javalite","version":"4.35.0","name":"Protocol Buffers [Lite]","projectUrl":"https://developers.google.com/protocol-buffers/","licenseName":"BSD 3-Clause License","licenseUrl":"https://opensource.org/licenses/BSD-3-Clause"}
            ]
        """.trimIndent()

        val parsed = OpenSourceLicensesCatalog.parseJson(sampleJson)
        assertEquals(4, parsed.size)

        val byId = parsed.associateBy { it.id }
        assertEquals("MIT License", byId["org.jsoup:jsoup"]?.licenseName)
        assertEquals("Mozilla Public License 2.0", byId["org.mozilla:rhino"]?.licenseName)
        assertEquals("GNU General Public License v3.0", byId["com.github.TeamNewPipe:NewPipeExtractor"]?.licenseName)
        assertEquals("BSD 3-Clause License", byId["com.google.protobuf:protobuf-javalite"]?.licenseName)
        assertTrue(OpenSourceLicensesCatalog.noticeTextFor("MIT License").contains("MIT copyright"))
        assertTrue(OpenSourceLicensesCatalog.noticeTextFor("Mozilla Public License 2.0").contains("MPL-2.0"))
        assertTrue(OpenSourceLicensesCatalog.noticeTextFor("GNU General Public License v3.0").contains("GPL-3.0"))
    }

    @Test
    fun `generated Gradle license manifest includes resolved project dependencies and real license variety`() {
        val candidates = listOf(
            File("build/generated/assets/generateOpenSourceLicenses/${OpenSourceLicensesCatalog.ASSET_FILE_NAME}"),
            File("app/build/generated/assets/generateOpenSourceLicenses/${OpenSourceLicensesCatalog.ASSET_FILE_NAME}"),
        )
        val manifest = candidates.firstOrNull { it.isFile }
            ?: error("Generated license manifest not found in ${candidates.map { it.path }}")

        val parsed = OpenSourceLicensesCatalog.parseJson(manifest.readText())
        assertTrue("Expected at least 50 resolved runtime components, got ${parsed.size}", parsed.size >= 50)

        val byArtifact = parsed.associateBy { it.artifact }
        assertEquals("GNU General Public License v3.0", byArtifact["NewPipeExtractor"]?.licenseName)
        assertEquals("MIT License", byArtifact["jsoup"]?.licenseName)
        assertEquals("Mozilla Public License 2.0", byArtifact["rhino"]?.licenseName)
        assertEquals("BSD 3-Clause License", byArtifact["protobuf-javalite"]?.licenseName)
        assertEquals("The Unlicense", byArtifact["nanojson"]?.licenseName)
        assertEquals("Apache License 2.0", byArtifact["coil"]?.licenseName)
        assertEquals("Apache License 2.0", byArtifact["media3-exoplayer"]?.licenseName)
        assertEquals("Apache License 2.0", byArtifact["haze-android"]?.licenseName)
        assertFalse(parsed.any { it.version.isBlank() })

        val integrated = OpenSourceLicensesCatalog.integratedLibraries().associateBy { it.id }
        assertEquals("Apache License 2.0", integrated["io.github.kyant0:backdrop"]?.licenseName)
        assertEquals("MIT License", integrated["com.github.QWEA0:liquidglass"]?.licenseName)
        assertTrue(OpenSourceLicensesCatalog.noticeTextFor("Apache License 2.0").contains("Kyant"))
        assertTrue(OpenSourceLicensesCatalog.noticeTextFor("MIT License").contains("pandadog"))
    }
}
