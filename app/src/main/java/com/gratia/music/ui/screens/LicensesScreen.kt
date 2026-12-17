package com.gratia.music.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.ui.LocalBottomPadding
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.JetBrainsMono
import com.gratia.music.ui.theme.SpaceGrotesk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val libraries by produceState<List<OpenSourceLibrary>>(initialValue = emptyList(), context) {
        value = withContext(Dispatchers.IO) {
            OpenSourceLicensesCatalog.loadFromAssets(context)
        }
    }

    var searchQuery by remember { mutableStateOf("") }
    var selectedLicenseFilter by remember { mutableStateOf<String?>(null) }
    var inspectedLibrary by remember { mutableStateOf<OpenSourceLibrary?>(null) }
    var showGratiaNotice by remember { mutableStateOf(false) }

    val licenseBuckets = remember(libraries) {
        libraries.groupingBy { it.licenseName }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { it.key to it.value }
    }

    val filteredLibraries = remember(libraries, searchQuery, selectedLicenseFilter) {
        libraries.filter { lib ->
            val matchesFilter = selectedLicenseFilter == null || lib.licenseName == selectedLicenseFilter
            val q = searchQuery.trim()
            val matchesQuery = q.isEmpty() ||
                lib.name.contains(q, ignoreCase = true) ||
                lib.id.contains(q, ignoreCase = true) ||
                lib.licenseName.contains(q, ignoreCase = true)
            matchesFilter && matchesQuery
        }
    }

    val bottomInset = LocalBottomPadding.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background)
            .statusBarsPadding()
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            IconButton(
                onClick = onNavigateBack,
                modifier = Modifier
                    .size(36.dp)
                    .border(0.5.dp, GratiaTheme.colors.glassBorder, CircleShape)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    modifier = Modifier.size(18.dp),
                    tint = GratiaTheme.colors.textPrimary
                )
            }
            Text(
                text = "Open-Source Licenses",
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                color = GratiaTheme.colors.textPrimary
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = bottomInset + 32.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 1. Gratia Application License (distinct from third-party libraries)
            item(key = "gratia_gpl3") {
                LicenseSectionHeader("APPLICATION LICENSE")
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(GratiaTheme.colors.surface)
                        .border(0.5.dp, GratiaTheme.colors.glassBorder.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                        .clickable { showGratiaNotice = true }
                        .padding(16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Gratia Music Player",
                                fontFamily = SpaceGrotesk,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                color = GratiaTheme.colors.textPrimary
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = OpenSourceLicensesCatalog.GRATIA_LICENSE_NAME,
                                fontFamily = Inter,
                                fontWeight = FontWeight.Medium,
                                fontSize = 13.sp,
                                color = GratiaTheme.colors.accent
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = "Inspect license",
                            tint = GratiaTheme.colors.textSecondary.copy(alpha = 0.6f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = OpenSourceLicensesCatalog.GRATIA_LICENSE_SUMMARY,
                        fontFamily = Inter,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = GratiaTheme.colors.textSecondary
                    )
                }
            }

            // 2. Third-Party Components Header + Search + Filter
            item(key = "third_party_header") {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "THIRD-PARTY COMPONENTS",
                        fontFamily = Inter,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp,
                        letterSpacing = 1.sp,
                        color = GratiaTheme.colors.textSecondary
                    )
                    Text(
                        text = "${filteredLibraries.size} of ${libraries.size}",
                        fontFamily = Inter,
                        fontSize = 11.sp,
                        color = GratiaTheme.colors.textSecondary
                    )
                }

                Spacer(Modifier.height(8.dp))

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search library, package or license", fontFamily = Inter, fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear", modifier = Modifier.size(18.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                if (licenseBuckets.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = selectedLicenseFilter == null,
                            onClick = { selectedLicenseFilter = null },
                            label = { Text("All (${libraries.size})", fontFamily = Inter, fontSize = 12.sp) }
                        )
                        licenseBuckets.forEach { (licName, count) ->
                            FilterChip(
                                selected = selectedLicenseFilter == licName,
                                onClick = {
                                    selectedLicenseFilter = if (selectedLicenseFilter == licName) null else licName
                                },
                                label = { Text("$licName ($count)", fontFamily = Inter, fontSize = 12.sp) }
                            )
                        }
                    }
                }
            }

            if (libraries.isEmpty()) {
                item(key = "licenses_empty") {
                    Text(
                        text = "Resolved dependency license inventory is generated with the application build.",
                        fontFamily = Inter,
                        fontSize = 13.sp,
                        color = GratiaTheme.colors.textSecondary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp)
                    )
                }
            } else {
                items(filteredLibraries, key = { it.id + "@" + it.version }) { lib ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(GratiaTheme.colors.surface)
                            .border(0.5.dp, GratiaTheme.colors.glassBorder.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            .clickable { inspectedLibrary = lib }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = lib.name,
                                    fontFamily = Inter,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                    color = GratiaTheme.colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Text(
                                    text = lib.version,
                                    fontFamily = JetBrainsMono,
                                    fontSize = 11.sp,
                                    color = GratiaTheme.colors.textSecondary
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = lib.id,
                                fontFamily = JetBrainsMono,
                                fontSize = 11.sp,
                                color = GratiaTheme.colors.textSecondary.copy(alpha = 0.8f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = lib.licenseName,
                                fontFamily = Inter,
                                fontWeight = FontWeight.Medium,
                                fontSize = 12.sp,
                                color = GratiaTheme.colors.accent
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = "Inspect notice",
                            tint = GratiaTheme.colors.textSecondary.copy(alpha = 0.5f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }

    if (showGratiaNotice) {
        AlertDialog(
            onDismissRequest = { showGratiaNotice = false },
            title = {
                Text("Gratia · GNU GPL v3.0", fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = OpenSourceLicensesCatalog.GRATIA_LICENSE_SUMMARY,
                        fontFamily = Inter,
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )
                    OutlinedButton(
                        onClick = { openLicenseUrl(context, OpenSourceLicensesCatalog.GRATIA_LICENSE_URL) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.OpenInNew, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Read GNU GPL v3.0 License Text")
                    }
                    OutlinedButton(
                        onClick = { openLicenseUrl(context, "https://github.com/theonlyhussain/gratia") },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.OpenInNew, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Open Source Repository")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showGratiaNotice = false }) { Text("Close") }
            },
            containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
            titleContentColor = GratiaTheme.colors.textPrimary,
            textContentColor = GratiaTheme.colors.textSecondary
        )
    }

    inspectedLibrary?.let { lib ->
        AlertDialog(
            onDismissRequest = { inspectedLibrary = null },
            title = {
                Text(lib.name, fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${lib.id}:${lib.version}",
                        fontFamily = JetBrainsMono,
                        fontSize = 12.sp,
                        color = GratiaTheme.colors.textSecondary
                    )
                    Text(
                        text = lib.licenseName,
                        fontFamily = Inter,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = GratiaTheme.colors.accent
                    )
                    Text(
                        text = OpenSourceLicensesCatalog.noticeTextFor(lib.licenseName),
                        fontFamily = Inter,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = GratiaTheme.colors.textSecondary
                    )
                    if (lib.projectUrl.isNotBlank()) {
                        OutlinedButton(
                            onClick = { openLicenseUrl(context, lib.projectUrl) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.OpenInNew, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Project Website")
                        }
                    }
                    if (lib.licenseUrl.isNotBlank()) {
                        OutlinedButton(
                            onClick = { openLicenseUrl(context, lib.licenseUrl) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.OpenInNew, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Full License Notice")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { inspectedLibrary = null }) { Text("Close") }
            },
            containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
            titleContentColor = GratiaTheme.colors.textPrimary,
            textContentColor = GratiaTheme.colors.textSecondary
        )
    }
}

@Composable
private fun LicenseSectionHeader(title: String) {
    Text(
        text = title,
        fontFamily = Inter,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        letterSpacing = 1.sp,
        color = GratiaTheme.colors.textSecondary,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
    )
}

private fun openLicenseUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.onFailure {
        Toast.makeText(context, "Cannot open URL.", Toast.LENGTH_SHORT).show()
    }
}
