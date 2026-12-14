package com.app.market.data.remote.oppo

import com.app.market.domain.model.installed.InstalledPackage
import com.app.market.domain.model.market.AppSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Guards the OPPO catalog supplement: ROM-distributed system apps such as `com.oplus.aimemory`
 * only have a store *catalog* row and are never reported by `/update/global/v1/check`.
 *
 * The version numbers below are the values measured against the live CN catalog on 2026-12-14 and
 * are the whole point of this file — two of the rows are OLDER than the installed build.
 */
class OppoSearchSupplementTest {

    private fun local(
        packageName: String,
        versionCode: Long,
        displayName: String = "",
        isSystemApp: Boolean = true,
    ) = InstalledPackage(
        packageName = packageName,
        versionCode = versionCode,
        versionName = "",
        isSystemApp = isSystemApp,
        displayName = displayName,
    )

    /** The same mapping the production lookup uses (OppoApi.toApp delegates to this seam). */
    private fun toApp(resource: OppoResource, installed: InstalledPackage) =
        resource.toAppForTest(installed)

    @Test
    fun catalogRowNewerThanInstalledBecomesAnUpdate() {
        // 小布记忆: catalog 17.7.2 (17007002) vs installed 17.5.2 (17005002).
        val installed = local("com.oplus.aimemory", 17005002L, "小布记忆")
        val catalog = resource("com.oplus.aimemory", 17007002L, "17.7.2", "小布记忆")

        val updates = selectOppoUpdates(listOf(installed), listOf(catalog), ::toApp)

        assertEquals(1, updates.size)
        assertEquals(17007002L, updates.single().versionCode)
        assertEquals("17.7.2", updates.single().versionName)
        assertEquals(17005002L, updates.single().installedVersionCode)
        assertEquals(AppSource.OPPO, updates.single().source)
    }

    @Test
    fun catalogRowOlderThanInstalledIsNeverReportedAsAnUpdate() {
        // 小布扫一扫: catalog 16.3.13 (160313) vs installed 17.4.4 (17040400).
        // 小布指令:   catalog 17.2.4  (17002004) vs installed 17.7.2 (17007002).
        val installed = listOf(
            local("com.coloros.ocrscanner", 17040400L, "小布扫一扫"),
            local("com.coloros.shortcuts", 17007002L, "小布指令"),
        )
        val catalog = listOf(
            resource("com.coloros.ocrscanner", 160313L, "16.3.13", "小布扫一扫"),
            resource("com.coloros.shortcuts", 17002004L, "17.2.4", "小布指令"),
        )

        val updates = selectOppoUpdates(installed, catalog, ::toApp)

        assertTrue(updates.isEmpty(), "A staler catalog row must not surface as an update: $updates")
    }

    @Test
    fun equalVersionIsNotAnUpdate() {
        val installed = local("com.oplus.aimemory", 17007002L, "小布记忆")
        val catalog = resource("com.oplus.aimemory", 17007002L, "17.7.2", "小布记忆")

        assertTrue(selectOppoUpdates(listOf(installed), listOf(catalog), ::toApp).isEmpty())
    }

    @Test
    fun sourceResultsAreMergedAndTheNewestWins() {
        // The update endpoint reports one build, the catalog another; pick the newer of the two
        // instead of whichever happened to arrive last.
        val installed = local("com.oplus.aimemory", 17005002L, "小布记忆")
        val fromUpdate = resource("com.oplus.aimemory", 17006000L, "17.6.0", "小布记忆")
        val fromSearch = resource("com.oplus.aimemory", 17007002L, "17.7.2", "小布记忆")

        val updates = selectOppoUpdates(listOf(installed), listOf(fromUpdate, fromSearch), ::toApp)

        assertEquals(17007002L, updates.single().versionCode)
    }

    @Test
    fun packageMissingFromEverySourceIsSimplyAbsent() {
        val installed = local("com.oplus.aicall", 100L, "AI 通话")
        assertNull(selectOppoUpdates(listOf(installed), emptyList(), ::toApp).singleOrNull())
    }

    @Test
    fun supplementTargetsOnlyUnreportedOppoSystemPackages() {
        val installed = listOf(
            local("com.oplus.aimemory", 17005002L, "小布记忆"),
            local("com.heytap.market", 260860L, "软件商店"),      // already reported by update
            local("com.tencent.mm", 3000L, "微信", isSystemApp = false), // third party
            local("com.android.systemui", 37L, "系统界面"),        // not an OPPO-family package
        )
        val gap = selectSupplementTargets(installed, alreadyFound = setOf("com.heytap.market"))

        assertEquals(listOf("com.oplus.aimemory"), gap.map { it.packageName })
    }

    @Test
    fun supplementSkipsPackagesWithoutALabelBecauseNameLookupNeverResolves() {
        // Measured: querying the catalog by package name returns 0 hits for every one of these,
        // while the local label resolves all of them. An unlabeled package cannot be looked up.
        val installed = listOf(
            local("com.oplus.aimemory", 17005002L, "小布记忆"),
            local("com.oplus.unlabeled", 1L, ""),
        )
        val gap = selectSupplementTargets(installed, alreadyFound = emptySet())

        assertEquals(listOf("com.oplus.aimemory"), gap.map { it.packageName })
    }

    @Test
    fun supplementIsBoundedSoAColdCheckStaysPredictable() {
        val installed = (1..100).map { local("com.oplus.pkg$it", 1L, "包$it") }
        val gap = selectSupplementTargets(installed, alreadyFound = emptySet())

        assertEquals(OPPO_SUPPLEMENT_TEST_MAX, gap.size)
    }

    @Test
    fun userVisiblePackagesSurviveTheCap() {
        // 213 OPPO-family packages exist on a real device and only ~14 have a launcher entry. The
        // cap must not starve the ones the user can actually open.
        val filler = (1..200).map { local("com.oplus.svc$it", 1L, "服务$it") }
        val visible = local("com.coloros.ocrscanner", 17040400L, "小布扫一扫")
        val gap = selectSupplementTargets(
            installed = filler + visible,
            alreadyFound = emptySet(),
            isUserVisible = { it == "com.coloros.ocrscanner" },
        )

        assertEquals(OPPO_SUPPLEMENT_TEST_MAX, gap.size)
        assertTrue(gap.any { it.packageName == "com.coloros.ocrscanner" },
            "A launcher-visible package must outrank filler")
        assertEquals("com.coloros.ocrscanner", gap.first().packageName)
    }

    private fun resource(
        packageName: String,
        versionCode: Long,
        versionName: String,
        displayName: String,
    ) = OppoResource(
        appId = 1L,
        versionId = 1L,
        packageName = packageName,
        displayName = displayName,
        versionName = versionName,
        versionCode = versionCode,
        size = 80_911_888L,
        sizeDescription = "77.2 MB",
        md5 = "358e87a5a247373758a62171f640614b",
        checksum = "50e3580980d92123ba62c291a518c3d8",
        icon = "",
        url = "https://istore.oppomobile.com/download/v1/26249542",
        brief = "你的专属记忆空间",
        description = "",
        downloadCount = 341140080L,
        downloadCountDescription = "3.4 亿次安装",
        commentCount = 0L,
        rating = 0f,
        changeLog = "",
        category = "便捷生活",
        registrationNum = "",
        ageClassification = "",
        screenshots = emptyList(),
        hdScreenshots = emptyList(),
        patches = emptyList(),
        isAd = false,
    )
}
