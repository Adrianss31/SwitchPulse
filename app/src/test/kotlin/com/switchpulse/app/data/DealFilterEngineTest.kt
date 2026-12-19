package com.switchpulse.app.data

import com.switchpulse.app.data.model.Deal
import com.switchpulse.app.data.model.FilterSettings
import com.switchpulse.app.data.model.LikedGame
import com.switchpulse.app.data.model.Platform
import com.switchpulse.app.data.model.PlatformFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.temporal.ChronoUnit

class DealFilterEngineTest {

    private fun sampleDeal(
        id: String,
        platform: Platform,
        regular: Double,
        discounted: Double,
        pct: Int,
        rank: Int,
        endsAtIso: String? = null,
        title: String = "Game $id",
        hotScore: Double = 0.0
    ) = Deal(
        id = id,
        nsuid = "70010000000$id",
        title = title,
        publisher = "Pub",
        platform = platform,
        regularPriceEur = regular,
        discountedPriceEur = discounted,
        discountPercent = pct,
        endsAtIso = endsAtIso,
        imageUrl = null,
        eshopUrl = "https://www.nintendo.com/it-it/$id",
        popularityRank = rank,
        hotScore = hotScore
    )

    @Test
    fun `filterTopTen filters discount, regular price, blacklist, platform, and caps at 10`() {
        val raw = listOf(
            sampleDeal("1", Platform.SWITCH_2, 59.99, 8.99, 85, 1),
            sampleDeal("2", Platform.SWITCH_2, 29.99, 26.99, 10, 2), // filtered: discount < 30
            sampleDeal("3", Platform.SWITCH_1, 4.99, 0.99, 80, 3),   // filtered: regular < 10
            sampleDeal("4", Platform.SWITCH_1, 59.99, 19.79, 67, 4), // filtered: blacklisted
            sampleDeal("5", Platform.SWITCH_1, 39.99, 14.99, 63, 5)
        ) + (6..20).map { idx ->
            sampleDeal(idx.toString(), Platform.SWITCH_2, 49.99, 24.99, 50, idx)
        }

        val settings = FilterSettings(
            minDiscountPercent = 30,
            minRegularPriceEur = 10f,
            blacklistIds = setOf("4")
        )

        val allTop = DealFilterEngine.filterTopTen(raw, settings, PlatformFilter.ALL)
        assertEquals(10, allTop.size)
        assertEquals(listOf("1", "5", "6", "7", "8", "9", "10", "11", "12", "13"), allTop.map { it.id })

        val sw2Only = DealFilterEngine.filterTopTen(raw, settings, PlatformFilter.SWITCH_2)
        assertTrue(sw2Only.all { it.platform == Platform.SWITCH_2 })
        assertEquals("1", sw2Only.first().id)

        val sw1Only = DealFilterEngine.filterTopTen(raw, settings, PlatformFilter.SWITCH_1)
        assertEquals(listOf("5"), sw1Only.map { it.id })
    }

    @Test
    fun `expiry formatting detects today and tomorrow`() {
        val now = Instant.parse("2026-11-15T12:00:00Z")
        val in10Hours = now.plus(10, ChronoUnit.HOURS).toString()
        val in30Hours = now.plus(30, ChronoUnit.HOURS).toString()
        val in5Days = now.plus(5, ChronoUnit.DAYS).toString()

        assertEquals("Scade oggi", DealFilterEngine.formatExpiryShort(in10Hours, now))
        assertEquals("Scade domani", DealFilterEngine.formatExpiryShort(in30Hours, now))
        assertEquals("5g rimasti", DealFilterEngine.formatExpiryShort(in5Days, now))

        assertTrue(DealFilterEngine.isUrgentExpiry(in10Hours, now))
        assertTrue(DealFilterEngine.isUrgentExpiry(in30Hours, now))
        assertFalse(DealFilterEngine.isUrgentExpiry(in5Days, now))
    }

    @Test
    fun `filterTopTen sorts by hotScore when present and deduplicates editions per platform view`() {
        val raw = listOf(
            sampleDeal("101", Platform.SWITCH_1, 49.99, 24.99, 50, 5, title = "BALL x PIT", hotScore = 88.0),
            sampleDeal("102", Platform.SWITCH_2, 49.99, 24.99, 50, 64, title = "BALL x PIT – Nintendo Switch™ 2 Edition", hotScore = 92.5),
            sampleDeal("103", Platform.SWITCH_1, 39.99, 9.99, 75, 1, title = "Evergreen Old Sale", hotScore = 70.0)
        )
        val settings = FilterSettings(minDiscountPercent = 20, minRegularPriceEur = 5f)

        val all = DealFilterEngine.filterTopTen(raw, settings, PlatformFilter.ALL)
        assertEquals(listOf("102", "103"), all.map { it.id })

        val sw1 = DealFilterEngine.filterTopTen(raw, settings, PlatformFilter.SWITCH_1)
        assertEquals(listOf("101", "103"), sw1.map { it.id })

        val sw2 = DealFilterEngine.filterTopTen(raw, settings, PlatformFilter.SWITCH_2)
        assertEquals(listOf("102"), sw2.map { it.id })
    }

    @Test
    fun `selectCandidatesForAi excludes filtered-out deals so AI evaluates eligible Top 30 titles`() {
        val lowDiscount = sampleDeal("low-disc", Platform.SWITCH_1, 59.99, 53.99, 10, 1, hotScore = 99.0)
        val cheapBase = sampleDeal("cheap", Platform.SWITCH_1, 4.99, 0.99, 80, 2, hotScore = 95.0)
        val blacklisted = sampleDeal("bl", Platform.SWITCH_1, 39.99, 19.99, 50, 3, hotScore = 94.0)
        val eligible1 = sampleDeal("ok-1", Platform.SWITCH_1, 39.99, 19.99, 50, 4, title = "Despot's Game", hotScore = 70.0)
        val eligible2 = sampleDeal("ok-2", Platform.SWITCH_2, 49.99, 24.99, 50, 5, title = "Hades II", hotScore = 88.0)

        val settings = FilterSettings(
            minDiscountPercent = 30,
            minRegularPriceEur = 10f,
            blacklistIds = setOf("bl")
        )

        val candidates = DealFilterEngine.selectCandidatesForAi(
            rawDeals = listOf(lowDiscount, cheapBase, blacklisted, eligible1, eligible2),
            settings = settings,
            limit = 40
        )

        assertEquals(listOf("ok-2", "ok-1"), candidates.map { it.id })
    }

    @Test
    fun `selectCandidatesForAi aligns with personal taste ranking even when raw hotScore is lower`() {
        val liked = LikedGame(
            id = "hades-1",
            title = "Hades",
            steamTagIds = listOf(3959, 1716, 4885),
            steamTagNames = listOf("Roguelite", "Roguelike", "Azione"),
            gameCategories = listOf("action", "indie"),
            rating = 5
        )
        val matchingLowerHot = sampleDeal("match", Platform.SWITCH_1, 29.99, 14.99, 50, 2, title = "Dead Cells", hotScore = 55.0)
            .copy(
                steamReviewCount = 50000,
                steamTagIds = listOf(3959, 1716, 4885),
                steamTagNames = listOf("Roguelite", "Roguelike", "Azione"),
                gameCategories = listOf("action", "indie")
            )
        val higherHotUnrelated = sampleDeal("unrelated", Platform.SWITCH_1, 39.99, 19.99, 50, 1, title = "Kart Pro", hotScore = 65.0)
            .copy(
                steamReviewCount = 5000,
                steamTagIds = listOf(699, 701),
                steamTagNames = listOf("Corse", "Sport"),
                gameCategories = listOf("racing")
            )

        val settings = FilterSettings(
            minDiscountPercent = 30,
            minRegularPriceEur = 10f,
            likedGames = listOf(liked),
            recommendationWeight = 100
        )

        val visibleTop = DealFilterEngine.filterTopTen(
            rawDeals = listOf(higherHotUnrelated, matchingLowerHot),
            settings = settings,
            limit = 1
        )
        val candidates = DealFilterEngine.selectCandidatesForAi(
            rawDeals = listOf(higherHotUnrelated, matchingLowerHot),
            settings = settings,
            limit = 1
        )

        assertEquals(listOf("match"), visibleTop.map { it.id })
        assertEquals(listOf("match"), candidates.map { it.id })
    }

    @Test
    fun `filterAllEligible keeps all eligible deals beyond Top 30 cap for global search`() {
        val raw = (1..45).map { idx ->
            sampleDeal(idx.toString(), Platform.SWITCH_1, 39.99, 14.99, 63, idx, hotScore = 100.0 - idx)
        }
        val settings = FilterSettings(minDiscountPercent = 30, minRegularPriceEur = 10f)

        val top30 = DealFilterEngine.filterTopTen(raw, settings, PlatformFilter.ALL, limit = 30)
        val allEligible = DealFilterEngine.filterAllEligible(raw, settings, PlatformFilter.ALL)

        assertEquals(30, top30.size)
        assertEquals(45, allEligible.size)
        assertEquals("45", allEligible.last().id)
    }

    @Test
    fun `selectCandidatesForAi excludes already-rated games across all platforms and reserves non-overlapping acclaimed gem slots`() {
        val ratedSw2 = sampleDeal("rated-sw2", Platform.SWITCH_2, 29.99, 14.99, 50, 1, title = "Hollow Knight", hotScore = 115.0)
        val fillers = (1..60).map { idx ->
            sampleDeal("fill-$idx", Platform.SWITCH_1, 39.99, 19.99, 50, idx + 1, title = "Filler Game $idx", hotScore = 110.0 - idx)
        }
        val deepGem = sampleDeal("deep-gem", Platform.SWITCH_1, 19.99, 4.99, 75, 95, title = "Pentiment", hotScore = 40.0)
            .copy(publisher = "Microsoft Studios", steamReviewCount = 9500, steamPositivePercent = 95)

        val settings = FilterSettings(
            minDiscountPercent = 30,
            minRegularPriceEur = 10f,
            likedGames = listOf(LikedGame(id = "rated-sw2", title = "Hollow Knight", rating = 5))
        )

        val candidates = DealFilterEngine.selectCandidatesForAi(
            rawDeals = listOf(ratedSw2) + fillers + deepGem,
            settings = settings,
            limit = 65
        )

        assertFalse("Already-rated library title must not consume an AI slot", candidates.any { it.id == "rated-sw2" })
        assertTrue("High-sentiment acclaimed gem outside raw top-40 should get a reserved AI slot", candidates.any { it.id == "deep-gem" })
    }
}
