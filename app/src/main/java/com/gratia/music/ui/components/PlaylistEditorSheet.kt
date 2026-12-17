package com.gratia.music.ui.components

import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.palette.graphics.Palette
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.gratia.music.data.model.SongEntity
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PlaylistEditorSheet(
    initialSong: SongEntity? = null,
    initialName: String = "",
    initialDescription: String = "",
    initialCoverArtUri: Uri? = null,
    onDismiss: () -> Unit,
    onSave: (name: String, description: String, customImageUri: Uri?) -> Unit,
    onAddMusic: ((name: String, description: String, customImageUri: Uri?) -> Unit)? = null
) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    var description by rememberSaveable(initialDescription) { mutableStateOf(initialDescription) }
    var customImageUri by rememberSaveable(initialCoverArtUri) { mutableStateOf(initialCoverArtUri) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var isSubmitting by remember { mutableStateOf(false) }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
        onResult = { uri ->
            if (uri != null) customImageUri = uri
        }
    )

    val context = LocalContext.current

    // Extract dominant colors from initial song art
    var dominantColors by remember { mutableStateOf(listOf(Color(0xFF2C2C2E), Color(0xFF1C1C1E))) }
    LaunchedEffect(initialSong) {
        val path = initialSong?.coverArtPath ?: initialSong?.artworkUrl
        if (!path.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                try {
                    val bitmap = com.gratia.music.artwork.ArtworkBitmapFetcher.loadBitmap(
                        context = context,
                        source = path,
                        fallbackUrl = initialSong?.artworkUrl,
                        coverSource = initialSong?.coverSource,
                        maxSizePx = com.gratia.music.artwork.ArtworkQuality.PREVIEW.maxPx,
                        allowHardware = false,
                        timeoutMs = 3_000L,
                    )
                    if (bitmap != null) {
                        val palette = Palette.from(bitmap).generate()
                        val colors = listOfNotNull(
                            palette.getVibrantColor(Color.Transparent.toArgb()),
                            palette.getDarkVibrantColor(Color.Transparent.toArgb()),
                            palette.getMutedColor(Color.Transparent.toArgb())
                        ).filter { it != Color.Transparent.toArgb() }.map { Color(it) }
                        
                        if (colors.isNotEmpty()) {
                            dominantColors = if (colors.size == 1) listOf(colors[0], colors[0].copy(alpha = 0.6f)) else colors
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    // Animated gradient
    val infiniteTransition = rememberInfiniteTransition(label = "gradient")
    val animatedOffset by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1000f,
        animationSpec = infiniteRepeatable(
            animation = tween(15000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "gradientOffset"
    )

    val pagerState = rememberPagerState(pageCount = { 5 })

    fun effectiveCoverUri(): Uri? = if (pagerState.currentPage == 0) customImageUri else null

    fun submitSave() {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            validationError = "Please enter a playlist name"
            return
        }
        if (isSubmitting) return
        isSubmitting = true
        onSave(trimmedName, description.trim(), effectiveCoverUri())
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxHeight(0.92f),
        containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.background),
        dragHandle = { BottomSheetDefaults.DragHandle(color = GratiaTheme.colors.glassBorder) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 4.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Cancel",
                    fontFamily = Inter,
                    color = GratiaTheme.colors.textSecondary,
                    fontSize = 16.sp,
                    modifier = Modifier.clickable { onDismiss() }.padding(vertical = 8.dp, horizontal = 4.dp)
                )
                Text(
                    text = "New Playlist",
                    fontFamily = SpaceGrotesk,
                    color = GratiaTheme.colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                val canSubmit = name.isNotBlank() && !isSubmitting
                Text(
                    text = "Done",
                    fontFamily = Inter,
                    color = if (canSubmit) GratiaTheme.colors.accent else GratiaTheme.colors.textSecondary.copy(alpha = 0.45f),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable { submitSave() }
                        .padding(vertical = 8.dp, horizontal = 4.dp)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Cover Carousel
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(216.dp),
                pageSpacing = 14.dp,
                contentPadding = PaddingValues(horizontal = 56.dp)
            ) { page ->
                val isSelectedPage = pagerState.currentPage == page
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(20.dp))
                        .then(
                            if (isSelectedPage) {
                                Modifier.border(
                                    1.5.dp,
                                    GratiaTheme.colors.accent.copy(alpha = 0.7f),
                                    RoundedCornerShape(20.dp),
                                )
                            } else Modifier
                        )
                        .clickable {
                            if (page == 0) {
                                photoPickerLauncher.launch(
                                    androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (page == 0) {
                        if (customImageUri != null) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                AsyncImage(
                                    model = ImageRequest.Builder(context)
                                        .data(customImageUri)
                                        .crossfade(true)
                                        .build(),
                                    contentDescription = "Custom Cover",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                IconButton(
                                    onClick = { customImageUri = null },
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(8.dp)
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.6f))
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove cover",
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        } else {
                            Box(
                                modifier = Modifier.fillMaxSize().background(GratiaTheme.colors.surfaceHover),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(
                                        modifier = Modifier.size(56.dp).clip(CircleShape).background(GratiaTheme.colors.accent),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.CameraAlt,
                                            contentDescription = "Pick Image",
                                            tint = Color.White
                                        )
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = "Choose cover",
                                        fontFamily = Inter,
                                        fontSize = 13.sp,
                                        color = GratiaTheme.colors.textSecondary,
                                    )
                                }
                            }
                        }
                    } else {
                        val brush = when (page) {
                            1 -> Brush.linearGradient(dominantColors)
                            2 -> Brush.radialGradient(dominantColors, radius = 800f + animatedOffset)
                            3 -> Brush.sweepGradient(dominantColors)
                            4 -> Brush.verticalGradient(dominantColors.reversed())
                            else -> Brush.linearGradient(dominantColors)
                        }
                        Box(
                            modifier = Modifier.fillMaxSize().background(brush),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = name.trim().takeIf { it.isNotBlank() } ?: "Playlist",
                                fontFamily = SpaceGrotesk,
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                }
            }

            // Pager Indicators
            Row(
                Modifier.height(24.dp).fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                repeat(5) { iteration ->
                    val color = if (pagerState.currentPage == iteration) GratiaTheme.colors.textPrimary else GratiaTheme.colors.surfaceHover
                    Box(
                        modifier = Modifier
                            .padding(4.dp)
                            .clip(CircleShape)
                            .background(color)
                            .size(6.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Title Field
            BasicTextField(
                value = name,
                onValueChange = {
                    name = it
                    if (validationError != null && it.isNotBlank()) validationError = null
                },
                textStyle = TextStyle(
                    color = GratiaTheme.colors.textPrimary,
                    fontSize = 24.sp,
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                ),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                cursorBrush = SolidColor(GratiaTheme.colors.accent),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                decorationBox = { innerTextField ->
                    Box(contentAlignment = Alignment.Center) {
                        if (name.isEmpty()) {
                            Text(
                                text = "Playlist Name",
                                color = GratiaTheme.colors.textSecondary.copy(alpha = 0.7f),
                                fontSize = 24.sp,
                                fontFamily = SpaceGrotesk,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        innerTextField()
                    }
                }
            )
            if (validationError != null) {
                Text(
                    text = validationError!!,
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    color = GratiaTheme.colors.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                )
            }

            HorizontalDivider(color = GratiaTheme.colors.glassBorder)

            // Description Field
            BasicTextField(
                value = description,
                onValueChange = { description = it },
                textStyle = TextStyle(
                    color = GratiaTheme.colors.textPrimary,
                    fontSize = 16.sp,
                    fontFamily = Inter
                ),
                cursorBrush = SolidColor(GratiaTheme.colors.accent),
                modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                decorationBox = { innerTextField ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (description.isEmpty()) {
                            Text(
                                text = "Add description",
                                color = GratiaTheme.colors.textSecondary,
                                fontSize = 16.sp,
                                fontFamily = Inter
                            )
                        }
                        innerTextField()
                    }
                }
            )

            HorizontalDivider(color = GratiaTheme.colors.glassBorder)

            Spacer(modifier = Modifier.height(12.dp))

            if (initialSong != null) {
                SongRow(
                    song = initialSong,
                    index = 0,
                    isActive = false,
                    isPlaying = false,
                    onClick = {}
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Add Music Button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        val trimmedName = name.trim()
                        if (trimmedName.isEmpty()) {
                            validationError = "Please enter a playlist name"
                            return@clickable
                        }
                        if (isSubmitting) return@clickable
                        if (onAddMusic != null) {
                            isSubmitting = true
                            onAddMusic(trimmedName, description.trim(), effectiveCoverUri())
                        } else {
                            submitSave()
                        }
                    }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    modifier = Modifier.size(48.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = GratiaTheme.colors.surfaceHover
                ) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Add Music",
                            tint = GratiaTheme.colors.textPrimary
                        )
                    }
                }
                Spacer(Modifier.width(16.dp))
                Text(
                    text = "Add Music",
                    fontFamily = Inter,
                    fontSize = 16.sp,
                    color = GratiaTheme.colors.textPrimary
                )
            }
            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}
