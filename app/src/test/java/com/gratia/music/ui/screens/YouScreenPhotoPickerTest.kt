package com.gratia.music.ui.screens

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.ProfileImageSlot
import com.gratia.music.data.ProfileImageStorage
import com.gratia.music.data.ThemeOption
import com.gratia.music.data.db.GratiaDatabase
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.updater.UpdateManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class YouScreenPhotoPickerTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun createValidPng(name: String, color: Int = Color.CYAN): File {
        val file = tempFolder.newFile(name)
        val bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
        }
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()
        return file
    }

    @Test
    fun `ProfileImageStorage copies valid images, cleans legacy files, and rejects invalid URIs`() = runBlocking {
        ProfileImageStorage.clearSlotImages(context, ProfileImageSlot.AVATAR)
        ProfileImageStorage.clearSlotImages(context, ProfileImageSlot.BANNER)

        // Create legacy root file to confirm cleanup when slot updates
        val legacyAvatar = File(context.filesDir, "profile_avatar_legacy.jpg").apply {
            writeBytes(byteArrayOf(1, 2, 3))
        }

        val firstPng = createValidPng("avatar1.png", Color.RED)
        val savedFirst = ProfileImageStorage.persistImage(context, ProfileImageSlot.AVATAR, Uri.fromFile(firstPng))
        assertNotNull(savedFirst)
        assertTrue(ProfileImageStorage.isReadableImageFile(savedFirst))
        assertTrue(savedFirst!!.endsWith(".png"))
        assertFalse("Legacy avatar file should be cleaned after replacement", legacyAvatar.exists())

        // Invalid / non-image file must be rejected cleanly and preserve previous valid image
        val corruptFile = tempFolder.newFile("corrupt.bin").apply {
            writeText("not-a-valid-image-payload")
        }
        val rejected = ProfileImageStorage.persistImage(context, ProfileImageSlot.AVATAR, Uri.fromFile(corruptFile))
        assertNull(rejected)
        assertTrue("Previous valid avatar must remain on disk", ProfileImageStorage.isReadableImageFile(savedFirst))

        // Unreadable / nonexistent URI also returns null without leaving temp files behind
        val missing = ProfileImageStorage.persistImage(
            context,
            ProfileImageSlot.AVATAR,
            Uri.fromFile(File(tempFolder.root, "does_not_exist.png")),
        )
        assertNull(missing)
        val profileDir = File(context.filesDir, "profile_images")
        assertTrue(profileDir.listFiles()?.none { it.name.startsWith("tmp_") } == true)

        // Replacing with a new image removes the previous file in the same slot
        val secondPng = createValidPng("avatar2.png", Color.BLUE)
        val savedSecond = ProfileImageStorage.persistImage(context, ProfileImageSlot.AVATAR, Uri.fromFile(secondPng))
        assertNotNull(savedSecond)
        assertNotEquals(savedFirst, savedSecond)
        assertTrue(File(savedSecond!!).exists())
        assertFalse("Superseded avatar file should be deleted", File(savedFirst).exists())

        // Banner slot stays independent
        val bannerPng = createValidPng("banner1.png", Color.GREEN)
        val savedBanner = ProfileImageStorage.persistImage(context, ProfileImageSlot.BANNER, Uri.fromFile(bannerPng))
        assertNotNull(savedBanner)
        ProfileImageStorage.clearSlotImages(context, ProfileImageSlot.AVATAR)
        assertFalse(File(savedSecond).exists())
        assertTrue("Clearing avatar must not delete banner", File(savedBanner!!).exists())

        ProfileImageStorage.clearSlotImages(context, ProfileImageSlot.BANNER)
    }

    @Test
    fun `YouScreen uses PickVisualMedia ImageOnly and persists selection across cancel, invalid file, and reopen`() {
        runBlocking {
            ProfileImageStorage.clearSlotImages(context, ProfileImageSlot.AVATAR)
            ProfileImageStorage.clearSlotImages(context, ProfileImageSlot.BANNER)
        }

        val db = Room.inMemoryDatabaseBuilder(context, GratiaDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val validAvatarPng = createValidPng("picked_avatar.png", Color.MAGENTA)
        val validBannerPng = createValidPng("picked_banner.png", Color.YELLOW)
        val corruptBanner = tempFolder.newFile("broken_image.jpg").apply {
            writeText("corrupted bytes")
        }

        val launched = mutableListOf<Pair<ActivityResultContract<*, *>, Any?>>()
        val queuedResponses = ArrayDeque<Uri?>()

        val testRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                launched += contract to input
                val response = if (queuedResponses.isNotEmpty()) queuedResponses.removeFirst() else null
                @Suppress("UNCHECKED_CAST")
                dispatchResult(requestCode, response as O)
            }
        }
        val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = testRegistry
        }

        var reopenCounter by mutableIntStateOf(0)

        try {
            compose.setContent {
                GratiaTheme(themeOption = ThemeOption.DARK) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                        if (reopenCounter >= 0) {
                            key(reopenCounter) {
                                YouScreen(
                                    onNavigateBack = {},
                                    onNavigateToStorage = {},
                                    onNavigateToListeningHistory = {},
                                    onNavigateToAppearance = {},
                                    onNavigateToEqualizer = {},
                                    onNavigateToUpdate = {},
                                    onNavigateToLibrarySettings = {},
                                    onNavigateToAbout = {},
                                    onNavigateToPlayback = {},
                                    onNavigateToLyrics = {},
                                    onNavigateToDownloads = {},
                                    profileDaoProvider = { db.userProfileDao() },
                                    updateManagerProvider = { UpdateManager(context) },
                                )
                            }
                        }
                    }
                }
            }
            compose.waitForIdle()

            // Enter Edit mode
            compose.onNodeWithContentDescription("Edit Profile").performClick()
            compose.waitForIdle()

            // 1. Tap Avatar option -> PickVisualMedia(ImageOnly) launches (never OpenDocument / GetContent), valid image saves
            queuedResponses.addLast(Uri.fromFile(validAvatarPng))
            compose.onNodeWithTag("profile_avatar_picker").performClick()
            compose.waitUntil(timeoutMillis = 5_000L) {
                runBlocking { db.userProfileDao().getProfileOnce()?.avatarPath != null }
            }
            compose.waitForIdle()

            assertEquals(1, launched.size)
            assertTrue(
                "Expected PickVisualMedia contract, got ${launched[0].first}",
                launched[0].first is ActivityResultContracts.PickVisualMedia,
            )
            val avatarRequest = launched[0].second as PickVisualMediaRequest
            assertEquals(ActivityResultContracts.PickVisualMedia.ImageOnly, avatarRequest.mediaType)
            compose.onNodeWithContentDescription("Avatar").assertIsDisplayed()

            val persistedAfterPick = runBlocking { db.userProfileDao().getProfileOnce() }
            assertNotNull(persistedAfterPick?.avatarPath)
            assertTrue(File(persistedAfterPick!!.avatarPath!!).exists())

            // 2. Cancel Picker on Avatar (null result) -> existing Avatar MUST remain intact
            queuedResponses.addLast(null)
            compose.onNodeWithTag("profile_avatar_picker").performClick()
            compose.waitForIdle()
            assertEquals(2, launched.size)
            assertTrue(launched[1].first is ActivityResultContracts.PickVisualMedia)
            compose.onNodeWithContentDescription("Avatar").assertIsDisplayed()
            assertEquals(
                persistedAfterPick.avatarPath,
                runBlocking { db.userProfileDao().getProfileOnce()?.avatarPath },
            )

            // 3. Pick invalid/corrupt image for Banner -> fails gracefully without setting banner or clearing avatar
            queuedResponses.addLast(Uri.fromFile(corruptBanner))
            compose.onNodeWithTag("profile_banner_picker").performClick()
            compose.waitUntil(timeoutMillis = 5_000L) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                org.robolectric.shadows.ShadowToast.getTextOfLatestToast() == "Couldn't load selected image"
            }
            compose.waitForIdle()
            val afterCorruptBanner = runBlocking { db.userProfileDao().getProfileOnce() }
            assertEquals(persistedAfterPick.avatarPath, afterCorruptBanner?.avatarPath)
            assertNull(afterCorruptBanner?.bannerPath)

            // 4. Pick valid Banner image -> saves and previews
            queuedResponses.addLast(Uri.fromFile(validBannerPng))
            compose.onNodeWithTag("profile_banner_picker").performClick()
            compose.waitUntil(timeoutMillis = 5_000L) {
                runBlocking { db.userProfileDao().getProfileOnce()?.bannerPath != null }
            }
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Banner").assertIsDisplayed()

            // Verify every launched contract was PickVisualMedia(ImageOnly) and no permission request ever ran
            assertTrue(launched.all { (contract, input) ->
                contract is ActivityResultContracts.PickVisualMedia &&
                    (input as? PickVisualMediaRequest)?.mediaType == ActivityResultContracts.PickVisualMedia.ImageOnly
            })

            // 5. Simulate leaving and reopening Settings (fresh YouScreen composition backed by same Room DB)
            compose.runOnUiThread { reopenCounter++ }
            compose.waitUntil(timeoutMillis = 5_000L) {
                compose.onAllNodesWithContentDescription("Avatar").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Avatar").assertIsDisplayed()
            compose.onNodeWithContentDescription("Banner").assertIsDisplayed()

            // 6. Remove Picture persists cleared avatar
            compose.onNodeWithContentDescription("Edit Profile").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Remove Picture").performClick()
            compose.waitUntil(timeoutMillis = 5_000L) {
                runBlocking { db.userProfileDao().getProfileOnce()?.avatarPath == null }
            }
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Avatar").assertDoesNotExist()
            compose.onNodeWithContentDescription("Banner").assertIsDisplayed()
        } finally {
            runCatching {
                compose.runOnUiThread { reopenCounter = -1 }
                compose.waitForIdle()
            }
            db.close()
            runBlocking {
                ProfileImageStorage.clearSlotImages(context, ProfileImageSlot.AVATAR)
                ProfileImageStorage.clearSlotImages(context, ProfileImageSlot.BANNER)
            }
        }
    }
}
