package id.warung.monitor.feature.order.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.OrderCursor
import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.OrderRevision
import id.warung.monitor.core.database.RoomSyncTombstoneRecorder
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.CustomerInfo
import id.warung.monitor.feature.order.domain.OrderItem
import id.warung.monitor.feature.order.domain.OrderScreenMode
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import id.warung.monitor.feature.order.domain.buildOrderText
import id.warung.monitor.feature.order.domain.defaultPempekCatalog
import id.warung.monitor.feature.order.domain.HistoryFilter
import id.warung.monitor.feature.order.domain.HomeStats
import id.warung.monitor.feature.order.domain.dayOf
import id.warung.monitor.feature.order.domain.instantOnDay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OrderRepositoryTest {

    private lateinit var database: MonitorDatabase
    private lateinit var repository: RoomOrderRepository
    private var clock = 1_000L

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = RoomOrderRepository(
            dao = database.orders(),
            storeDao = database.storeSettings(),
            syncTombstones = RoomSyncTombstoneRecorder(database.sync()),
        ) { clock }
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun state() = CreateOrderUiState(
        customer = CustomerInfo(name = "Ahmad", phone = "628111"),
        selectedItems = listOf(OrderItem(defaultPempekCatalog().first(), 2)),
        paymentMethod = "QRIS",
        shippingIdr = "10000",
    )

    private suspend fun seedOrder(
        createdAt: Long,
        total: Long = 10_000L,
        phone: String = "628111",
        updatedAt: Long = createdAt,
    ): Long = database.orders().insert(
        OrderEntity(
            customerName = "Pelanggan",
            customerPhone = phone,
            dateText = "",
            mode = "CatalogOrder",
            paymentMethod = "QRIS",
            instructions = "",
            discountIdr = "",
            shippingIdr = "",
            taxPercent = "",
            customChargeAmount = "",
            customChargeDesc = "",
            grandTotal = total,
            createdAt = createdAt,
            updatedAt = updatedAt,
        ),
        emptyList(),
    )

    @Test
    fun save_then_load_round_trips_the_form() = runTest {
        val id = repository.save(state())

        val loaded = repository.load(id)
        assertEquals(id, loaded?.first)
        val restored = loaded?.second
        assertEquals("Ahmad", restored?.customer?.name)
        assertEquals("QRIS", restored?.paymentMethod)
        assertEquals("10000", restored?.shippingIdr)
        assertEquals(2, restored?.selectedItems?.single()?.qty)
        assertEquals(state().grandTotal, restored?.grandTotal)
    }

    @Test
    fun saving_with_an_id_updates_instead_of_duplicating() = runTest {
        val id = repository.save(state())
        clock = 2_000L

        val same = repository.save(state().copy(paymentMethod = "COD"), id)

        assertEquals(id, same)
        assertEquals(1, database.orders().count())
        assertEquals("COD", repository.load(id)?.second?.paymentMethod)
        val row = database.orders().all().single().order
        assertEquals(id, row.id)
        assertEquals(1_000L, row.createdAt)
        assertEquals(2_000L, row.updatedAt)
    }

    @Test
    fun resaving_in_the_same_millisecond_bumps_the_lww_version() = runTest {
        val id = repository.save(state())

        repository.save(state().copy(paymentMethod = "COD"), id)

        val row = database.orders().find(id)!!.order
        assertEquals(1_001L, row.updatedAt)
    }

    @Test
    fun a_picked_date_becomes_created_at_and_survives_reopening() = runTest {
        val picked = 1_750_000_000_000L
        val id = repository.save(
            state().copy(
                customer = state().customer.copy(
                    orderInstant = picked,
                    dateText = "15 Des 2026 14:30",
                ),
            ),
        )

        val row = database.orders().all().single().order
        assertEquals(picked, row.createdAt)
        // The label is rebuilt from the instant in the store zone (WITA).
        assertEquals(
            TimeZoneSetting.DEFAULT.format(picked),
            repository.load(id)?.second?.customer?.dateText,
        )
        assertEquals(picked, repository.load(id)?.second?.customer?.orderInstant)
    }

    @Test
    fun re_saving_an_old_order_without_a_pick_keeps_its_origin_day() = runTest {
        clock = 1_000L
        val id = repository.save(state())
        clock = 9_999_999L

        repository.save(state().copy(paymentMethod = "COD"), id)

        val row = database.orders().all().single().order
        assertEquals(1_000L, row.createdAt)
        assertEquals(9_999_999L, row.updatedAt)
    }

    @Test
    fun saving_with_a_deleted_id_inserts_a_fresh_order() = runTest {
        val id = repository.save(state())
        repository.delete(id)

        val newId = repository.save(state(), id)

        assertTrue(newId != id)
        assertEquals(1, database.orders().count())
    }

    @Test
    fun delete_removes_the_order_from_storage() = runTest {
        val id = repository.save(state())

        assertTrue(repository.delete(id))
        assertNull(repository.load(id))
        assertEquals(0, database.orders().all().size)
    }

    @Test
    fun deleting_in_the_same_millisecond_creates_a_strictly_newer_tombstone() = runTest {
        val id = repository.save(state())
        val uid = database.orders().find(id)!!.order.uid

        assertTrue(repository.delete(id))

        val tombstone = database.sync().tombstone("orders", uid)
        assertEquals(1_001L, tombstone?.deletedAt)
    }

    @Test
    fun revision_tracks_saved_and_deleted_orders() = runTest {
        assertEquals(OrderRevision(0L, 0L), repository.observeRevision().first())

        clock = 1_000L
        val id = repository.save(state())
        assertEquals(OrderRevision(1L, 1_000L), repository.observeRevision().first())

        clock = 2_000L
        repository.save(state().copy(paymentMethod = "COD"), id)
        assertEquals(OrderRevision(1L, 2_000L), repository.observeRevision().first())

        assertTrue(repository.delete(id))
        assertEquals(OrderRevision(0L, 0L), repository.observeRevision().first())
    }

    @Test
    fun revision_ignores_an_older_edit_that_keeps_the_newest_timestamp() = runTest {
        val first = seedOrder(createdAt = 100L, updatedAt = 1_000L)
        seedOrder(createdAt = 200L, updatedAt = 5_000L)
        val before = repository.observeRevision().first()

        val row = database.orders().find(first)!!.order
        database.orders().updateOrder(row.copy(updatedAt = 1_500L, paymentMethod = "COD"))

        assertEquals(OrderRevision(2L, 5_000L), before)
        assertEquals(before, repository.observeRevision().first())
    }

    @Test
    fun totals_are_aggregated_in_sql() = runTest {
        seedOrder(createdAt = 100L, total = 10_000L, phone = "628111")
        seedOrder(createdAt = 200L, total = 20_000L, phone = " 628111 ")
        seedOrder(createdAt = 300L, total = 5_000L, phone = "628222")
        seedOrder(createdAt = 400L, total = 7_000L, phone = "")

        val totals = repository.observeTotals().first()

        assertEquals(4, totals.orderCount)
        assertEquals(42_000L, totals.revenue)
        assertEquals(2, totals.distinctPhones)
        assertEquals(1, totals.anonymousOrders)
    }

    @Test
    fun chart_and_keyset_pages_stay_inside_the_requested_window() = runTest {
        val oldest = seedOrder(createdAt = 100L, total = 1_000L)
        val sameTimeLow = seedOrder(createdAt = 200L, total = 2_000L)
        val sameTimeHigh = seedOrder(createdAt = 200L, total = 3_000L)
        val newest = seedOrder(createdAt = 300L, total = 4_000L)
        seedOrder(createdAt = 400L, total = 5_000L)
        seedOrder(createdAt = 50L, total = 6_000L)

        assertEquals(4, repository.countOrders(100L, 400L))

        val chart = repository.observeChart(100L, 400L).first()
        assertEquals(
            listOf(100L to 1_000L, 200L to 2_000L, 200L to 3_000L, 300L to 4_000L),
            chart.map { it.createdAt to it.grandTotal },
        )

        val pageOne = repository.pageOrders(100L, 400L, cursor = null, limit = 2)
        assertEquals(listOf(newest, sameTimeHigh), pageOne.map { it.order.id })

        val cursor = OrderCursor(pageOne.last().order.createdAt, pageOne.last().order.id)
        val pageTwo = repository.pageOrders(100L, 400L, cursor = cursor, limit = 2)
        assertEquals(listOf(sameTimeLow, oldest), pageTwo.map { it.order.id })

        val lastCursor = OrderCursor(pageTwo.last().order.createdAt, pageTwo.last().order.id)
        assertTrue(repository.pageOrders(100L, 400L, cursor = lastCursor, limit = 2).isEmpty())
    }

    @Test
    fun charge_mode_order_keeps_the_free_amount() = runTest {
        val id = repository.save(
            CreateOrderUiState(
                mode = OrderScreenMode.ChargeWithoutCatalog,
                customChargeAmount = "50000",
                customChargeDesc = "Ongkos kirim khusus",
            ),
        )

        val restored = repository.load(id)?.second
        assertEquals(OrderScreenMode.ChargeWithoutCatalog, restored?.mode)
        assertEquals("50000", restored?.customChargeAmount)
        assertEquals(50_000L, restored?.grandTotal)
    }

    @Test
    fun store_settings_default_then_round_trip_through_the_repository() = runTest {
        assertEquals(StoreSettings(), repository.storeSettings())

        val saved = StoreSettings(
            name = "Warung A",
            phone = "0812",
            tiktok = "warunga",
            showPhone = false,
            showTiktok = true,
        )
        repository.saveStoreSettings(saved)

        assertEquals(saved, repository.storeSettings())
        assertEquals(saved, repository.observeStoreSettings().first())
    }

    @Test
    fun deleting_store_settings_falls_back_to_the_default() = runTest {
        repository.saveStoreSettings(StoreSettings(name = "Warung A", phone = "0812"))

        assertTrue(repository.deleteStoreSettings())

        assertEquals(StoreSettings(), repository.storeSettings())
        assertEquals(StoreSettings(), repository.observeStoreSettings().first())
        assertFalse(repository.deleteStoreSettings())
    }

    @Test
    fun recreating_store_settings_in_one_millisecond_is_newer_than_its_tombstone() = runTest {
        repository.saveStoreSettings(StoreSettings(name = "Warung A"))
        assertTrue(repository.deleteStoreSettings())
        repository.saveStoreSettings(StoreSettings(name = "Warung B"))

        assertEquals(1_001L, database.sync().tombstone("store", "1")?.deletedAt)
        assertEquals(1_002L, database.storeSettings().settings()?.updatedAt)
    }

    @Test
    fun shared_saved_order_uses_the_receipt_format_and_the_store_zone() = runTest {
        val id = repository.save(state())
        val saved = database.orders().find(id)!!
        val store = StoreSettings(
            name = "Warung A",
            phone = "0812",
            tiktok = "warunga",
            showTiktok = false,
            timeZone = TimeZoneSetting.Wita,
        )

        val receiptState = OrderMapper.toReceiptState(saved, store)
        val text = buildOrderText(receiptState, store)

        assertTrue(text.startsWith("*WARUNG A*"))
        assertTrue(text.contains("WA: 0812"))
        assertFalse(text.contains("TikTok:"))
        // The receipt shows the date and clock in the store's zone.
        val zonedDate = store.timeZone.format(1_000L)
        val dateLine = text.lines().single { it.startsWith("Tgl Pesanan") }
        assertTrue(dateLine.endsWith(": $zonedDate"))
        assertTrue(text.contains("Pempek bulat"))
        val qtyLine = text.lines().single { it.trimStart().startsWith("2x") }
        assertTrue(qtyLine.startsWith("  2x 80.000"))
        assertTrue(qtyLine.endsWith("160.000"))
        assertTrue(text.contains("*Total Harga : Rp 170.000*"))
        assertTrue(text.endsWith("TERIMA KASIH SUDAH ORDER\n"))
    }

    @Test
    fun editing_an_order_replaces_it_in_place_without_duplicating_lines() = runTest {
        clock = 1_000L
        val id = repository.save(state())
        clock = 5_000L

        val edited = state().copy(
            customer = state().customer.copy(name = "Ahmad Fauzi", phone = "628222"),
            selectedItems = listOf(OrderItem(state().selectedItems.single().product, 3)),
            paymentMethod = "COD",
        )
        val same = repository.save(edited, id)

        assertEquals(id, same)
        assertEquals(1, database.orders().count())
        val saved = database.orders().find(id)!!
        assertEquals(1, saved.items.size)
        assertEquals(3, saved.items.single().qty)
        assertEquals("Ahmad Fauzi", saved.order.customerName)
        assertEquals("628222", saved.order.customerPhone)
        // The first save time is the order's day; only the touch time moves.
        assertEquals(1_000L, saved.order.createdAt)
        assertEquals(5_000L, saved.order.updatedAt)
    }

    @Test
    fun re_saving_a_loaded_order_keeps_its_instant_even_after_the_store_zone_is_read_again() = runTest {
        val zone = TimeZoneSetting.Wita.zone
        val saved = LocalDateTime(2026, 12, 15, 9, 15)
            .toInstant(zone).toEpochMilliseconds()
        val id = repository.save(
            state().copy(
                customer = state().customer.copy(
                    dateText = TimeZoneSetting.Wita.format(saved),
                    orderInstant = saved,
                ),
            ),
        )

        // What the form does when the cashier reopens the order.
        val reopened = repository.load(id)!!.second
        clock = 42_000L
        repository.save(reopened.copy(paymentMethod = "Transfer"), id)

        val row = database.orders().all().single().order
        assertEquals(saved, row.createdAt)
        assertEquals(42_000L, row.updatedAt)
        assertEquals(TimeZoneSetting.Wita.format(saved), row.dateText)
        assertEquals(saved, repository.load(id)?.second?.customer?.orderInstant)
    }

    @Test
    fun picking_another_day_on_an_edit_moves_the_day_but_not_the_clock_time() = runTest {
        val zone = TimeZoneSetting.Wita.zone
        val first = LocalDateTime(2026, 12, 15, 14, 30)
            .toInstant(zone).toEpochMilliseconds()
        val id = repository.save(
            state().copy(
                customer = state().customer.copy(
                    dateText = TimeZoneSetting.Wita.format(first),
                    orderInstant = first,
                ),
            ),
        )

        val reopened = repository.load(id)!!.second
        val picked = instantOnDay(
            LocalDate(2026, 12, 20),
            reopened.customer.orderInstant!!,
            zone,
        )
        clock = 99_000L
        repository.save(
            reopened.copy(
                customer = reopened.customer.copy(
                    dateText = TimeZoneSetting.Wita.format(picked),
                    orderInstant = picked,
                ),
            ),
            id,
        )

        val row = database.orders().all().single().order
        assertEquals(picked, row.createdAt)
        assertEquals("20 Des 2026 14:30", row.dateText)
        assertEquals(99_000L, row.updatedAt)
    }

    @Test
    fun a_stale_label_on_the_state_never_becomes_the_stored_date() = runTest {
        val zone = TimeZoneSetting.Wita.zone
        val saved = LocalDateTime(2026, 12, 15, 8, 0)
            .toInstant(zone).toEpochMilliseconds()
        val id = repository.save(state().copy(customer = state().customer.copy(orderInstant = saved)))

        // The label is derived from `created_at`; a hand-edited or stale text
        // on the state cannot overwrite the stored instant.
        clock = 7_000L
        repository.save(
            state().copy(
                customer = state().customer.copy(
                    dateText = "01 Jan 2020 11:11",
                    orderInstant = saved,
                ),
            ),
            id,
        )

        val row = database.orders().all().single().order
        assertEquals(saved, row.createdAt)
        assertEquals(TimeZoneSetting.Wita.format(saved), row.dateText)
    }

    @Test
    fun a_new_order_saved_twice_keeps_two_separate_days() = runTest {
        clock = 1_000L
        val first = repository.save(state().copy(paymentMethod = "QRIS"))
        clock = 2_000L
        val second = repository.save(state().copy(paymentMethod = "COD"))

        assertTrue(first != second)
        assertEquals(2, database.orders().count())
        val rows = database.orders().all().associateBy { it.order.id }
        assertEquals(1_000L, rows[first]?.order?.createdAt)
        assertEquals(2_000L, rows[second]?.order?.createdAt)
    }

    @Test
    fun a_picked_day_reads_as_the_same_day_on_home_history_and_the_report() = runTest {
        val zone = TimeZoneSetting.Wita.zone
        // 00:30 WITA on 10 Des is still 9 Des in UTC: the day must follow the
        // store zone everywhere, never the device or the database's UTC view.
        val picked = LocalDateTime(2026, 12, 10, 0, 30)
            .toInstant(zone).toEpochMilliseconds()
        val id = repository.save(
            state().copy(customer = state().customer.copy(orderInstant = picked)),
        )

        // Two days after the order, so the seven-day chart covers 10 Des.
        val now = LocalDateTime(2026, 12, 12, 10, 0)
            .toInstant(zone).toEpochMilliseconds()
        val day = dayOf(picked, zone)

        val chartStart = day.atStartOfDayIn(zone).toEpochMilliseconds()
        val chartEnd = day.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds()
        val chart = repository.observeChart(chartStart, chartEnd).first()
        val totals = repository.observeTotals().first()
        val statsDay = HomeStats
            .from(totals, chart, now = now, zone = zone)
            .daily
            .filter { it.day == "10/12" }
        assertEquals(1, statsDay.single().orderCount)
        assertEquals(1, chart.size)

        val dateWindow = HistoryFilter.Date.window(zone, now, day)!!
        assertEquals(
            listOf(id),
            repository
                .pageOrders(dateWindow.start, dateWindow.end, cursor = null, limit = 50)
                .map { it.order.id },
        )
        val todayWindow = HistoryFilter.Today.window(zone, now)!!
        assertTrue(
            repository
                .pageOrders(todayWindow.start, todayWindow.end, cursor = null, limit = 50)
                .isEmpty(),
        )
    }

    @Test
    fun changing_the_store_zone_relabels_an_order_without_moving_its_instant() = runTest {
        val wita = TimeZoneSetting.Wita.zone
        val picked = LocalDateTime(2026, 12, 15, 23, 30)
            .toInstant(wita).toEpochMilliseconds()
        val id = repository.save(
            state().copy(customer = state().customer.copy(orderInstant = picked)),
        )

        repository.saveStoreSettings(StoreSettings(timeZone = TimeZoneSetting.Wib))
        clock = 8_000L
        val reopened = repository.load(id)!!.second
        assertEquals("15 Des 2026 22:30", reopened.customer.dateText)
        repository.save(reopened, id)

        val row = database.orders().all().single().order
        assertEquals(picked, row.createdAt)
        assertEquals("15 Des 2026 22:30", row.dateText)
    }
}
