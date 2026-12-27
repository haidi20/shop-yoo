package id.warung.monitor.feature.order.domain

import id.warung.monitor.core.database.OrderChartPoint
import id.warung.monitor.core.database.OrderTotals
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/** Deterministic property test (no shrinking) for SQL totals to Home cards. */
class HomeStatsPropertyTest {

    @Test
    fun home_cards_match_an_independent_seven_day_oracle() {
        val random = Random(0x7E57_DA7A)
        val zones = listOf(
            "UTC",
            "Asia/Makassar",
            "America/New_York",
            "Europe/London",
            "Australia/Lord_Howe",
        ).map(ZoneId::of)
        val dayMillis = 86_400_000L
        val formatter = DateTimeFormatter.ofPattern("dd/MM")

        repeat(PROPERTY_CASES) { case ->
            val zone = zones[random.nextInt(zones.size)]
            val now = ZonedDateTime.of(
                2024 + random.nextInt(0, 7),
                1 + random.nextInt(0, 12),
                1 + random.nextInt(0, 28),
                random.nextInt(0, 24),
                random.nextInt(0, 60),
                0,
                0,
                zone,
            ).toInstant().toEpochMilli()
            val orderCount = random.nextInt(0, 10_000)
            val distinctPhones = if (orderCount == 0) 0 else random.nextInt(0, orderCount + 1)
            val anonymousOrders = if (orderCount == distinctPhones) {
                0
            } else {
                random.nextInt(0, orderCount - distinctPhones + 1)
            }
            val totals = OrderTotals(
                orderCount = orderCount,
                revenue = random.nextLong(0, 1_000_000_000_000L),
                distinctPhones = distinctPhones,
                anonymousOrders = anonymousOrders,
            )
            val points = List(random.nextInt(0, 81)) {
                OrderChartPoint(
                    createdAt = now + random.nextLong(-10 * dayMillis, 10 * dayMillis),
                    grandTotal = random.nextLong(0, 1_000_000L),
                )
            }

            val actual = HomeStats.from(totals, points, now, zone)
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val byDay = points.groupBy {
                Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate()
            }
            val expectedDaily = (6 downTo 0).map { offset ->
                val day = today.minusDays(offset.toLong())
                val dayPoints = byDay[day].orEmpty()
                DailySales(
                    day = day.format(formatter),
                    orderCount = dayPoints.size,
                    revenue = dayPoints.sumOf { it.grandTotal },
                )
            }
            val context = "case=$case zone=$zone now=$now points=${points.size}"

            assertEquals("$context order count", totals.orderCount, actual.orderCount)
            assertEquals(
                "$context customer count",
                totals.distinctPhones + totals.anonymousOrders,
                actual.customerCount,
            )
            assertEquals("$context revenue", totals.revenue, actual.revenue)
            assertEquals("$context seven bars", 7, actual.daily.size)
            assertEquals("$context daily bars", expectedDaily, actual.daily)
        }
    }

    private companion object {
        const val PROPERTY_CASES = 500
    }
}
