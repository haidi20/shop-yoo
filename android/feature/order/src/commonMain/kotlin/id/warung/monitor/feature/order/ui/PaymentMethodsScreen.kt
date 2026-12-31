package id.warung.monitor.feature.order.ui

import kotlin.time.Clock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.feature.order.domain.PaymentMethod

/** Destructive action color, readable on both themes with white text. */
private val PaymentDeleteRed = Color(0xFFD32F2F)

/**
 * WhatsApp Business style payment method list: every row opens an edit
 * sheet, the round `+` adds a method, and the trash icon deletes after
 * confirmation. All writes go through [onSave] and [onDelete], owned by the
 * caller so they reach Room.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaymentMethodsScreen(
    methods: List<PaymentMethod>,
    darkTheme: Boolean = true,
    onSave: (PaymentMethod) -> Unit = {},
    onDelete: (String) -> Unit = {},
    onBack: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    var editing by remember { mutableStateOf<PaymentMethod?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<PaymentMethod?>(null) }

    Box(modifier = modifier.fillMaxSize().background(colors.background)) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("payment-back")) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Kembali",
                        tint = colors.textPrimary,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Metode pembayaran",
                        color = colors.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${methods.size} metode",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                    )
                }
            }
            if (methods.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Belum ada metode pembayaran.\nKetuk + untuk menambah.",
                        color = colors.textSecondary,
                        fontSize = 15.sp,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().navigationBarsPadding(),
                    contentPadding = PaddingValues(bottom = 96.dp),
                ) {
                    items(methods, key = { it.id }) { method ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { editing = method }
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .testTag("payment-row-${method.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = method.name,
                                color = colors.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = { editing = method },
                                modifier = Modifier.testTag("payment-edit-${method.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Edit,
                                    contentDescription = "Ubah ${method.name}",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = { pendingDelete = method },
                                modifier = Modifier.testTag("payment-delete-${method.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteOutline,
                                    contentDescription = "Hapus ${method.name}",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        HorizontalDivider(color = colors.divider, thickness = 1.dp)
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
                .testTag("payment-add"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = "Tambah metode",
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
            PaymentMethodSheet(
                colors = colors,
                method = base,
                onCancel = {
                    editing = null
                    creating = false
                },
                onSave = { saved ->
                    onSave(
                        if (base == null) {
                            saved.copy(id = "pay_${Clock.System.now().toEpochMilliseconds()}")
                        } else {
                            saved.copy(id = base.id)
                        },
                    )
                    editing = null
                    creating = false
                },
            )
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = colors.card,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Hapus metode?") },
            text = {
                Text(
                    "\"${target.name}\" akan dihapus dari daftar. Pesanan yang sudah " +
                        "tersimpan tidak berubah.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDelete(target.id)
                        pendingDelete = null
                    },
                    modifier = Modifier.testTag("payment-delete-confirm"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PaymentDeleteRed,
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

/** Name field of one method; the id belongs to the caller. */
@Composable
private fun PaymentMethodSheet(
    colors: OrderColors,
    method: PaymentMethod?,
    onCancel: () -> Unit,
    onSave: (PaymentMethod) -> Unit,
) {
    var name by rememberSaveable(method?.id) { mutableStateOf(method?.name.orEmpty()) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .navigationBarsPadding()
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = if (method == null) "Metode baru" else "Ubah metode",
            color = colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(text = "Nama metode", color = colors.textSecondary, fontSize = 13.sp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.inputBox)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
            ) {
                BasicTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    cursorBrush = SolidColor(colors.accent),
                    textStyle = TextStyle(color = colors.textPrimary, fontSize = 15.sp),
                    modifier = Modifier.fillMaxWidth().testTag("payment-form-name"),
                    decorationBox = { inner ->
                        if (name.isEmpty()) {
                            Text(
                                text = "Contoh: QRIS",
                                color = colors.textSecondary,
                                fontSize = 15.sp,
                            )
                        }
                        inner()
                    },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                Text("Batal", color = colors.textPrimary, fontSize = 16.sp)
            }
            Button(
                onClick = { onSave(PaymentMethod(id = "", name = name.trim())) },
                enabled = name.isNotBlank(),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("payment-form-save"),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                    disabledContainerColor = colors.disabledContainer,
                    disabledContentColor = colors.disabledContent,
                ),
            ) {
                Text("Simpan", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            }
        }
    }
}
