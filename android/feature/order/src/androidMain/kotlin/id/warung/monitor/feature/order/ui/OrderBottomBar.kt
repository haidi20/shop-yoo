package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Tabs of the main shell; the center `+` is an action, not a tab. */
enum class OrderTab { Home, Settings }

/**
 * Bottom navigation: Home on the left, a round `+` in the center that opens
 * the order form, and Settings on the right.
 */
@Composable
fun OrderBottomBar(
    colors: OrderColors,
    selected: OrderTab?,
    onSelectHome: () -> Unit,
    onSelectSettings: () -> Unit,
    onCreateOrder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.card)
            .navigationBarsPadding()
            .height(64.dp)
            .testTag("order-bottom-bar"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().align(Alignment.Center),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BottomBarButton(
                colors = colors,
                icon = Icons.Filled.Home,
                label = "Beranda",
                selected = selected == OrderTab.Home,
                onClick = onSelectHome,
                tag = "nav-home",
            )
            Box(modifier = Modifier.size(76.dp))
            BottomBarButton(
                colors = colors,
                icon = Icons.Filled.Settings,
                label = "Pengaturan",
                selected = selected == OrderTab.Settings,
                onClick = onSelectSettings,
                tag = "nav-settings",
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = (-18).dp)
                .size(60.dp)
                .shadow(elevation = 6.dp, shape = CircleShape)
                .clip(CircleShape)
                .background(colors.accent)
                .clickable(onClick = onCreateOrder)
                .testTag("nav-create-order"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = "Buat pesanan",
                tint = colors.onAccent,
                modifier = Modifier.size(30.dp),
            )
        }
    }
}

@Composable
private fun BottomBarButton(
    colors: OrderColors,
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 6.dp)
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) colors.accent else colors.textSecondary,
            modifier = Modifier.size(24.dp),
        )
        Text(
            text = label,
            color = if (selected) colors.accent else colors.textSecondary,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}
