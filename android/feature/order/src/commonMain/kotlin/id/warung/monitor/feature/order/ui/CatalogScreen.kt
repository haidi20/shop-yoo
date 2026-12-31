package id.warung.monitor.feature.order.ui

import kotlin.time.Clock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.canonicalPurchaseUnits
import id.warung.monitor.feature.order.domain.formatIdr
import id.warung.monitor.feature.order.domain.isCanonicalPurchaseUnit

/** Destructive action color, readable on both themes with white text. */
private val CatalogDeleteRed = Color(0xFFD32F2F)

/**
 * Palette used for new products: one gradient pair per position, so added
 * items look like the WhatsApp Business catalog thumbnails.
 */
private val CatalogBadgePalette: List<Pair<Color, Color>> = listOf(
    Color(0xFF25D366) to Color(0xFF0B6B33),
    Color(0xFF4FC3F7) to Color(0xFF0D47A1),
    Color(0xFFFFB74D) to Color(0xFF8C5A19),
    Color(0xFFBA68C8) to Color(0xFF4A148C),
    Color(0xFFE57373) to Color(0xFF8E1B1B),
)

/**
 * WhatsApp Business style product catalog: a searchable list where every row
 * opens an edit sheet, a round `+` adds a product, and the trash icon deletes
 * after confirmation. All writes go through [onSave] and [onDelete], owned by
 * the caller so they reach Room.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogScreen(
    catalog: List<CatalogProduct>,
    darkTheme: Boolean = true,
    onSave: (CatalogProduct) -> Unit = {},
    onDelete: (String) -> Unit = {},
    onBack: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    var query by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<CatalogProduct?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<CatalogProduct?>(null) }
    val visible = remember(catalog, query) {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) catalog else catalog.filter { product ->
            product.name.lowercase().contains(needle) ||
                product.subtitle?.lowercase()?.contains(needle) == true
        }
    }

    Box(modifier = modifier.fillMaxSize().background(colors.background)) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("catalog-back")) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Kembali",
                        tint = colors.textPrimary,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Katalog produk",
                        color = colors.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${catalog.size} produk",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(colors.inputBox)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    cursorBrush = SolidColor(colors.accent),
                    textStyle = TextStyle(color = colors.textPrimary, fontSize = 15.sp),
                    modifier = Modifier.weight(1f).testTag("catalog-search"),
                    decorationBox = { innerTextField ->
                        if (query.isEmpty()) {
                            Text(
                                text = "Cari produk",
                                color = colors.textSecondary,
                                fontSize = 15.sp,
                            )
                        }
                        innerTextField()
                    },
                )
            }
            if (visible.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (catalog.isEmpty()) {
                            "Katalog masih kosong.\nKetuk + untuk menambah produk."
                        } else {
                            "Tidak ada produk yang cocok"
                        },
                        color = colors.textSecondary,
                        fontSize = 15.sp,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().navigationBarsPadding(),
                    contentPadding = PaddingValues(bottom = 96.dp),
                ) {
                    items(visible, key = { it.id }) { product ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { editing = product }
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                                .testTag("catalog-row-${product.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CatalogThumbnail(product = product, size = 48.dp)
                            Column(
                                modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                            ) {
                                Text(
                                    text = product.name,
                                    color = colors.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (!product.subtitle.isNullOrBlank()) {
                                    Text(
                                        text = product.subtitle,
                                        color = colors.textSecondary,
                                        fontSize = 12.sp,
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (!product.visibleInOrder) {
                                        Text(
                                            text = "bahan",
                                            color = colors.textSecondary,
                                            fontSize = 11.sp,
                                        )
                                    }
                                    Text(
                                        text = if (!product.visibleInOrder && product.price == 0L) {
                                            "-"
                                        } else {
                                            formatIdr(product.price)
                                        },
                                        color = colors.textSecondary,
                                        fontSize = 13.sp,
                                    )
                                    Text(
                                        text = product.purchaseUnit,
                                        color = colors.textSecondary,
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                            IconButton(
                                onClick = { editing = product },
                                modifier = Modifier.testTag("catalog-edit-${product.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Edit,
                                    contentDescription = "Ubah ${product.name}",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = { pendingDelete = product },
                                modifier = Modifier.testTag("catalog-delete-${product.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteOutline,
                                    contentDescription = "Hapus ${product.name}",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        HorizontalDivider(
                            color = colors.divider,
                            thickness = 1.dp,
                            modifier = Modifier.padding(start = 76.dp),
                        )
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(20.dp)
                .size(56.dp)
                .clip(CircleShape)
                .background(colors.accent)
                .clickable { creating = true }
                .testTag("catalog-add"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = "Tambah produk",
                tint = colors.onAccent,
                modifier = Modifier.size(28.dp),
            )
        }
    }

    if (editing != null || creating) {
        val base = editing
        ModalBottomSheet(
            onDismissRequest = {
                editing = null
                creating = false
            },
            containerColor = colors.background,
        ) {
            CatalogProductSheet(
                colors = colors,
                product = base,
                onCancel = {
                    editing = null
                    creating = false
                },
                onSave = { saved ->
                    val next = if (base == null) {
                        saved.copy(
                            id = "cat_${Clock.System.now().toEpochMilliseconds()}",
                            badgeColor1 = CatalogBadgePalette[catalog.size % CatalogBadgePalette.size].first,
                            badgeColor2 = CatalogBadgePalette[catalog.size % CatalogBadgePalette.size].second,
                        )
                    } else {
                        saved.copy(id = base.id)
                    }
                    onSave(next)
                    editing = null
                    creating = false
                },
            )
        }
    }

    if (pendingDelete != null) {
        val target = pendingDelete
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = colors.card,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Hapus produk?") },
            text = {
                Text(
                    "\"${target?.name}\" akan dihapus dari katalog. Pesanan yang sudah " +
                        "tersimpan tidak berubah. Riwayat pembelian yang memakai produk ini " +
                        "tetap tersimpan.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        target?.let { onDelete(it.id) }
                        pendingDelete = null
                    },
                    modifier = Modifier.testTag("catalog-delete-confirm"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CatalogDeleteRed,
                        contentColor = Color.White,
                    ),
                ) {
                    Text("Hapus", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Batal", color = colors.textPrimary)
                }
            },
        )
    }
}

/** Name, optional note and price; the id and colors belong to the caller. */
@Composable
private fun CatalogProductSheet(
    colors: OrderColors,
    product: CatalogProduct?,
    onCancel: () -> Unit,
    onSave: (CatalogProduct) -> Unit,
) {
    var name by rememberSaveable(product?.id) { mutableStateOf(product?.name.orEmpty()) }
    var subtitle by rememberSaveable(product?.id) { mutableStateOf(product?.subtitle.orEmpty()) }
    var price by rememberSaveable(product?.id) {
        mutableStateOf(product?.price?.toString().orEmpty())
    }
    var purchaseUnit by rememberSaveable(product?.id) {
        mutableStateOf(product?.purchaseUnit?.takeIf(::isCanonicalPurchaseUnit) ?: "pcs")
    }
    var visibleInOrder by rememberSaveable(product?.id) {
        mutableStateOf(product?.visibleInOrder ?: true)
    }
    val priceValue = price.toLongOrNull() ?: 0L
    val canSave = name.isNotBlank() && (!visibleInOrder || priceValue > 0L)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = if (product == null) "Produk baru" else "Ubah produk",
            color = colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        CatalogField(
            colors = colors,
            label = "Nama produk",
            value = name,
            placeholder = "Contoh: Pempek bulat",
            onValueChange = { name = it },
            tag = "catalog-form-name",
        )
        CatalogField(
            colors = colors,
            label = "Keterangan (opsional)",
            value = subtitle,
            placeholder = "Contoh: ± 900 gram",
            onValueChange = { subtitle = it },
            tag = "catalog-form-subtitle",
        )
        CatalogField(
            colors = colors,
            label = if (visibleInOrder) "Harga jual (Rp)" else "Harga jual (opsional)",
            value = price,
            placeholder = "80000",
            onValueChange = { input -> price = input },
            tag = "catalog-form-price",
            money = true,
        )
        if (!visibleInOrder) {
            Text(
                text = "Tidak dipakai bila barang tidak dijual ke pelanggan.",
                color = colors.textSecondary,
                fontSize = 12.sp,
            )
        }
        if (priceValue > 0L) {
            Text(
                text = formatIdr(priceValue),
                color = colors.textSecondary,
                fontSize = 13.sp,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(text = "Satuan beli", color = colors.textSecondary, fontSize = 13.sp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                canonicalPurchaseUnits.forEach { unit ->
                    FilterChip(
                        selected = purchaseUnit == unit,
                        onClick = { purchaseUnit = unit },
                        label = { Text(unit, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = colors.inputBox,
                            labelColor = colors.textSecondary,
                            selectedContainerColor = colors.accent,
                            selectedLabelColor = colors.onAccent,
                        ),
                        modifier = Modifier.testTag("catalog-form-purchase-unit-$unit"),
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.inputBox)
                .toggleable(
                    value = visibleInOrder,
                    role = Role.Switch,
                    onValueChange = { visibleInOrder = it },
                )
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag("catalog-form-visible-in-order"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Tampilkan di form order",
                    color = colors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = if (visibleInOrder) {
                        "Bisa dipilih saat membuat pesanan."
                    } else {
                        "Hanya dipakai saat mencatat pembelian."
                    },
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
            }
            Switch(
                checked = visibleInOrder,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = colors.onAccent,
                    checkedTrackColor = colors.accent,
                    uncheckedThumbColor = colors.textSecondary,
                    uncheckedTrackColor = colors.surfaceElevated,
                ),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onCancel,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.surfaceElevated,
                    contentColor = colors.textPrimary,
                ),
            ) {
                Text("Batal", fontWeight = FontWeight.SemiBold)
            }
            Button(
                onClick = {
                    onSave(
                        (product ?: CatalogProduct(
                            id = "",
                            name = name,
                            price = priceValue,
                            badgeColor1 = Color(0xFF25D366),
                            badgeColor2 = Color(0xFF0B6B33),
                            badgeLabel = name.take(2).uppercase(),
                        )).copy(
                            name = name.trim(),
                            subtitle = subtitle.trim().ifBlank { null },
                            price = priceValue,
                            badgeLabel = name.trim().take(2).uppercase(),
                            visibleInOrder = visibleInOrder,
                            purchaseUnit = purchaseUnit,
                        ),
                    )
                },
                enabled = canSave,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("catalog-form-save"),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                    disabledContainerColor = colors.disabledContainer,
                    disabledContentColor = colors.disabledContent,
                ),
            ) {
                Text("Simpan", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun CatalogField(
    colors: OrderColors,
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    tag: String,
    keyboardType: KeyboardType = KeyboardType.Text,
    money: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = label, color = colors.textSecondary, fontSize = 13.sp)
        BasicTextField(
            value = value,
            onValueChange = if (money) {
                { input -> onValueChange(normalizeMoneyDigits(input)) }
            } else {
                onValueChange
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = if (money) KeyboardType.Number else keyboardType,
            ),
            cursorBrush = SolidColor(colors.accent),
            textStyle = TextStyle(color = colors.textPrimary, fontSize = 16.sp),
            visualTransformation = if (money) {
                MoneyVisualTransformation()
            } else {
                VisualTransformation.None
            },
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(colors.inputBox)
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .testTag(tag),
            decorationBox = { innerTextField ->
                if (value.isEmpty()) {
                    Text(text = placeholder, color = colors.textSecondary, fontSize = 16.sp)
                }
                innerTextField()
            },
        )
    }
}

/** Gradient square with the product initials, like the order sheet. */
@Composable
private fun CatalogThumbnail(product: CatalogProduct, size: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(10.dp))
            .background(
                Brush.linearGradient(listOf(product.badgeColor1, product.badgeColor2)),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = product.badgeLabel,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
