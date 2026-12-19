package world.yemyat.slicepilot.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsNewCatalogTest {
    @Test
    fun freshInstallReturnsNull() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 69,
                currentVersionName = "1.15.0-android",
                previousVersionCode = -1,
                previousVersionName = null,
                isUpgradedFromUntrackedVersion = false,
            )
        assertNull(result)
    }

    @Test
    fun upgradeFromUntrackedOldVersionShowsRecentHighlights() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 69,
                currentVersionName = "1.15.0-android",
                previousVersionCode = -1,
                previousVersionName = null,
                isUpgradedFromUntrackedVersion = true,
            )
        assertNotNull(result)
        assertEquals("1.15.0", result!!.currentVersionName)
        assertNull(result.previousVersionName)
        assertTrue(result.isRecentHighlightsFallback)
        assertEquals(7, result.entries.size)
        assertEquals(69, result.entries.first().versionCode)
        assertEquals(60, result.entries.last().versionCode)
    }

    @Test
    fun upgradeFrom1213To1214ShowsPrintablesBrowserSignIn() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 87,
                currentVersionName = "1.21.4-android",
                previousVersionCode = 86,
                previousVersionName = "1.21.3-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNotNull(result)
        assertEquals("1.21.4", result!!.currentVersionName)
        assertEquals("1.21.3", result.previousVersionName)
        assertEquals(listOf(87), result.entries.map { it.versionCode })
        assertEquals(listOf(WhatsNewIcon.PRINTABLES_SIGN_IN), result.entries.map { it.icon })
    }

    @Test
    fun upgradeFrom1212To1213ShowsCustomizerFixesAndFusionForm() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 86,
                currentVersionName = "1.21.3-android",
                previousVersionCode = 85,
                previousVersionName = "1.21.2-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNotNull(result)
        assertEquals("1.21.3", result!!.currentVersionName)
        assertEquals("1.21.2", result.previousVersionName)
        assertEquals(listOf(86, 86), result.entries.map { it.versionCode })
        assertEquals(
            listOf(WhatsNewIcon.PARAMETRIC_CUSTOMIZER, WhatsNewIcon.PARAMETRIC_CUSTOMIZER),
            result.entries.map { it.icon },
        )
    }

    @Test
    fun upgradeFrom1211To1212ShowsFilamentProfileAndBambuFixes() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 85,
                currentVersionName = "1.21.2-android",
                previousVersionCode = 84,
                previousVersionName = "1.21.1-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNotNull(result)
        assertEquals("1.21.2", result!!.currentVersionName)
        assertEquals("1.21.1", result.previousVersionName)
        assertEquals(
            listOf(WhatsNewIcon.FILAMENT_PROFILE, WhatsNewIcon.BAMBU_CLOUD),
            result.entries.map { it.icon },
        )
    }

    @Test
    fun upgradeFrom1210To1212AlsoShowsTheNewEntries() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 85,
                currentVersionName = "1.21.2-android",
                previousVersionCode = 83,
                previousVersionName = "1.21.0-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNotNull(result)
        assertEquals(2, result!!.entries.size)
    }

    @Test
    fun upgradeFrom1200To1210ShowsBambuCloudAndUploadFix() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 83,
                currentVersionName = "1.21.0-android",
                previousVersionCode = 82,
                previousVersionName = "1.20.0-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNotNull(result)
        assertEquals("1.21.0", result!!.currentVersionName)
        assertEquals(
            listOf(WhatsNewIcon.BAMBU_CLOUD, WhatsNewIcon.LAN_UPLOAD_PROGRESS),
            result.entries.map { it.icon },
        )
    }

    @Test
    fun upgradeFrom1192To1200ShowsMultiPrinterReleaseHighlights() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 82,
                currentVersionName = "1.20.0-android",
                previousVersionCode = 81,
                previousVersionName = "1.19.2-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNotNull(result)
        assertEquals("1.20.0", result!!.currentVersionName)
        assertEquals(listOf(82, 82, 82, 82), result.entries.map { it.versionCode })
        assertEquals(
            listOf(
                WhatsNewIcon.MULTI_PRINTER_LAN,
                WhatsNewIcon.MULTI_VENDOR_PROFILES,
                WhatsNewIcon.LIVE_TEMP_SPEED,
                WhatsNewIcon.CAMERA_AND_SIGNIN,
            ),
            result.entries.map { it.icon },
        )
    }

    @Test
    fun upgradeFrom1183To1190ShowsFlushControls() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 79,
                currentVersionName = "1.19.0-android",
                previousVersionCode = 78,
                previousVersionName = "1.18.3-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNotNull(result)
        assertEquals(listOf(79), result!!.entries.map { it.versionCode })
        assertEquals(WhatsNewIcon.FLUSH_COLOURS, result.entries.single().icon)
    }

    @Test
    fun flushEntryStaysHiddenOnTheCurrentRelease() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 78,
                currentVersionName = "1.18.3-android",
                previousVersionCode = 75,
                previousVersionName = "1.18.0-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNull(result)
    }

    @Test
    fun upgradeFrom1170To1180ShowsSliceWithoutPrinter() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 75,
                currentVersionName = "1.18.0-android",
                previousVersionCode = 74,
                previousVersionName = "1.17.0-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNotNull(result)
        assertEquals(listOf(75), result!!.entries.map { it.versionCode })
        assertEquals(WhatsNewIcon.SLICE_WITHOUT_PRINTER, result.entries.single().icon)
    }

    @Test
    fun upgradeFrom1160To1180ShowsBothNewReleases() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 75,
                currentVersionName = "1.18.0-android",
                previousVersionCode = 73,
                previousVersionName = "1.16.0-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNotNull(result)
        assertEquals(listOf(75, 74), result!!.entries.map { it.versionCode })
    }

    @Test
    fun upgradeFrom1160To1170ShowsCurvedText() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 74,
                currentVersionName = "1.17.0-android",
                previousVersionCode = 73,
                previousVersionName = "1.16.0-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNotNull(result)
        assertEquals(listOf(74), result!!.entries.map { it.versionCode })
        assertEquals(WhatsNewIcon.TEXT_ENGRAVE, result.entries.single().icon)
    }

    @Test
    fun upgradeFrom1153To1160ShowsThePrintablesSignIn() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 73,
                currentVersionName = "1.16.0-android",
                previousVersionCode = 72,
                previousVersionName = "1.15.3-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNotNull(result)
        assertEquals(listOf(73), result!!.entries.map { it.versionCode })
        assertEquals(WhatsNewIcon.PRINTABLES_SIGN_IN, result.entries.single().icon)
    }

    @Test
    fun upgradeFromTrackedPreviousVersionShowsOnlyDelta() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 69,
                currentVersionName = "1.15.0-android",
                previousVersionCode = 68,
                previousVersionName = "1.14.2-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNotNull(result)
        assertEquals("1.15.0", result!!.currentVersionName)
        assertEquals("1.14.2", result.previousVersionName)
        assertFalse(result.isRecentHighlightsFallback)
        assertEquals(listOf(69), result.entries.map { it.versionCode })
    }

    @Test
    fun multiVersionJumpIncludesAllIntermediateFeatures() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 69,
                currentVersionName = "1.15.0-android",
                previousVersionCode = 62,
                previousVersionName = "1.12.2-android",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNotNull(result)
        assertEquals(listOf(69, 66, 66, 63, 63), result!!.entries.map { it.versionCode })
    }

    @Test
    fun sameOrOlderVersionShowsNothing() {
        val result =
            WhatsNewCatalog.resolve(
                currentVersionCode = 69,
                currentVersionName = "1.15.0-android",
                previousVersionCode = 69,
                previousVersionName = "1.15.0",
                isUpgradedFromUntrackedVersion = false,
            )
        assertNull(result)
    }
}
