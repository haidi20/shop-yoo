package id.warung.monitor.feature.order.domain

import id.warung.monitor.core.database.OrderChartPoint
import id.warung.monitor.core.database.OrderTotals
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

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
        ).map(TimeZone::of)
        val dayMillis = 86_400_000L

        repeat(PROPERTY_CASES) { case ->
            val zone = zones[random.nextInt(zones.size)]
            val now = LocalDateTime(
                2024 + random.nextInt(0, 7),
                1 + random.nextInt(0, 12),
                1 + random.nextInt(0, 28),
                random.nextInt(0, 24),
                random.nextInt(0, 60),
            ).toInstant(zone).toEpochMilliseconds()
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
            val today = Instant.fromEpochMilliseconds(now).toLocalDateTime(zone).date
            val byDay = points.groupBy {
                Instant.fromEpochMilliseconds(it.createdAt).toLocalDateTime(zone).date
            }
            val expectedDaily = (6 downTo 0).map { offset ->
                val day = today.minus(offset, DateTimeUnit.DAY)
                val dayPoints = byDay[day].orEmpty()
                DailySales(
                    day = "${day.day.toString().padStart(2, '0')}/" +
                        day.month.number.toString().padStart(2, '0'),
                    orderCount = dayPoints.size,
                    revenue = dayPoints.sumOf { it.grandTotal },
                )
            }
            val context = "case=$case zone=$zone now=$now points=${points.size}"

            assertEquals(totals.orderCount, actual.orderCount, "$context order count")
            assertEquals(
                totals.distinctPhones + totals.anonymousOrders,
                actual.customerCount,
                "$context customer count",
            )
            assertEquals(totals.revenue, actual.revenue, "$context revenue")
            assertEquals(7, actual.daily.size, "$context seven bars")
            assertEquals(expectedDaily, actual.daily, "$context daily bars")
        }
    }

    private companion object {
        const val PROPERTY_CASES = 500
    }
}
