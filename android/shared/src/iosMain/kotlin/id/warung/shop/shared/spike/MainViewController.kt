package id.warung.shop.shared.spike

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

fun MainViewController(rustStatus: String): UIViewController =
    ComposeUIViewController { Phase0SpikeScreen(rustStatus) }
