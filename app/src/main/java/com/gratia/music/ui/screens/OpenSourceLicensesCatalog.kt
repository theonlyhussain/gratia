package com.gratia.music.ui.screens

import android.content.Context
import org.json.JSONArray

data class OpenSourceLibrary(
    val id: String,
    val group: String,
    val artifact: String,
    val version: String,
    val name: String,
    val projectUrl: String,
    val licenseName: String,
    val licenseUrl: String,
)

object OpenSourceLicensesCatalog {
    const val ASSET_FILE_NAME = "open_source_licenses.json"
    const val GRATIA_LICENSE_NAME = "GNU General Public License v3.0 (GPL-3.0)"
    const val GRATIA_LICENSE_URL = "https://www.gnu.org/licenses/gpl-3.0.html"
    const val GRATIA_LICENSE_SUMMARY =
        "Gratia is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.\n\nThis program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE."

    fun integratedLibraries(): List<OpenSourceLibrary> = listOf(
        OpenSourceLibrary(
            id = "io.github.kyant0:backdrop",
            group = "io.github.kyant0",
            artifact = "backdrop",
            version = "2.0.2 (adapted)",
            name = "Kyant0 AndroidLiquidGlass (Backdrop)",
            projectUrl = "https://github.com/Kyant0/AndroidLiquidGlass",
            licenseName = "Apache License 2.0",
            licenseUrl = "https://www.apache.org/licenses/LICENSE-2.0.txt",
        ),
        OpenSourceLibrary(
            id = "com.github.QWEA0:liquidglass",
            group = "com.github.QWEA0",
            artifact = "liquidglass",
            version = "2.0.11 (reference)",
            name = "QWEA0 LiquidGlass Android (Design & Fallback Concepts)",
            projectUrl = "https://github.com/QWEA0/Liquid-Glass-Android",
            licenseName = "MIT License",
            licenseUrl = "https://opensource.org/licenses/MIT",
        ),
        OpenSourceLibrary(
            id = "com.github.elyesmansour:compose-floating-tab-bar",
            group = "com.github.elyesmansour",
            artifact = "compose-floating-tab-bar",
            version = "1.0.1 (adapted)",
            name = "Elyes Mansour Compose Floating Tab Bar",
            projectUrl = "https://github.com/elyesmansour/compose-floating-tab-bar",
            licenseName = "Apache License 2.0",
            licenseUrl = "https://www.apache.org/licenses/LICENSE-2.0.txt",
        ),
        OpenSourceLibrary(
            id = "pub.dev:liquid_glass_easy",
            group = "pub.dev",
            artifact = "liquid_glass_easy",
            version = "4.3.4 (adapted)",
            name = "Ahmed Gamil liquid_glass_easy (Selection Pill Motion)",
            projectUrl = "https://pub.dev/packages/liquid_glass_easy",
            licenseName = "MIT License",
            licenseUrl = "https://opensource.org/licenses/MIT",
        ),
    )

    fun loadFromAssets(context: Context): List<OpenSourceLibrary> {
        val raw = runCatching {
            context.assets.open(ASSET_FILE_NAME).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: ""
        val parsed = if (raw.isNotBlank()) parseJson(raw) else emptyList()
        val existingIds = parsed.mapTo(HashSet()) { it.id }
        val extras = integratedLibraries().filterNot { it.id in existingIds }
        return (parsed + extras).sortedWith(
            compareBy({ it.name.lowercase() }, { it.group.lowercase() }, { it.artifact.lowercase() })
        )
    }

    fun parseJson(rawJson: String): List<OpenSourceLibrary> {
        if (rawJson.isBlank()) return emptyList()
        val array = runCatching { JSONArray(rawJson) }.getOrNull() ?: return emptyList()
        val list = ArrayList<OpenSourceLibrary>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val group = obj.optString("group").trim()
            val artifact = obj.optString("artifact").trim()
            val version = obj.optString("version").trim()
            if (group.isBlank() || artifact.isBlank() || version.isBlank()) continue
            list += OpenSourceLibrary(
                id = obj.optString("id", "$group:$artifact"),
                group = group,
                artifact = artifact,
                version = version,
                name = obj.optString("name", artifact).ifBlank { artifact },
                projectUrl = obj.optString("projectUrl"),
                licenseName = obj.optString("licenseName").ifBlank { "See Component License" },
                licenseUrl = obj.optString("licenseUrl"),
            )
        }
        return list.sortedWith(compareBy({ it.name.lowercase() }, { it.group.lowercase() }, { it.artifact.lowercase() }))
    }

    fun noticeTextFor(licenseName: String): String = when {
        licenseName.contains("LGPL", ignoreCase = true) ||
            licenseName.contains("Lesser General Public License", ignoreCase = true) ->
            "Licensed under the GNU Lesser General Public License."
        licenseName.contains("GPL", ignoreCase = true) ||
            licenseName.contains("General Public License", ignoreCase = true) ->
            "Licensed under the GNU General Public License v3.0. Source code and modifications covered by this license must remain available under GPL-3.0 terms without additional restrictions."
        licenseName.contains("MPL", ignoreCase = true) || licenseName.contains("Mozilla", ignoreCase = true) ->
            "Licensed under the Mozilla Public License 2.0 (MPL-2.0). Modifications to Covered Software files must be made available under MPL-2.0 source terms."
        licenseName.contains("Apache", ignoreCase = true) ->
            "Licensed under the Apache License, Version 2.0. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Distributed on an \"AS IS\" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND.\n\nIncludes adapted Compose backdrop engine (com.kyant.backdrop): Copyright 2025 Kyant, modified by Gratia Music (2026) for Kotlin 2.0 / Compose 1.7 compatibility."
        licenseName.contains("MIT", ignoreCase = true) ->
            "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files, to deal in the Software without restriction, subject to the MIT copyright and permission notice.\n\nIncludes architecture, AGSL lens scaling, and accessibility/shader fallback concepts adapted from QWEA0/Liquid-Glass-Android: Copyright (c) 2025-2026 pandadog."
        licenseName.contains("BSD", ignoreCase = true) ->
            "Redistribution and use in source and binary forms, with or without modification, are permitted provided that the BSD copyright notice, conditions, and disclaimer are retained."
        licenseName.contains("Unlicense", ignoreCase = true) ->
            "Released into the public domain under The Unlicense without restriction."
        else -> "Refer to the component's upstream repository and POM notice for complete license terms."
    }
}
