package com.usbrepair.diagnostics.ui.preview

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import com.usbrepair.diagnostics.ui.UsbRepairActions
import com.usbrepair.diagnostics.ui.UsbRepairScreen
import com.usbrepair.diagnostics.ui.components.DriveDetailsContent
import com.usbrepair.diagnostics.ui.theme.UsbRepairTheme

class ScenarioProvider : PreviewParameterProvider<MockScenario> {
    override val values = MockUi.scenarios.asSequence()
}

/** Tabs stay clickable in interactive preview mode. */
@Composable
private fun Host(scenario: MockScenario, dark: Boolean) {
    var tab by remember { mutableStateOf(scenario.tab) }
    UsbRepairTheme(darkTheme = dark) {
        UsbRepairScreen(scenario.state, UsbRepairActions(), tab, onTabChange = { tab = it })
    }
}

@Preview(name = "Phone", device = "spec:width=411dp,height=891dp,dpi=420", showSystemUi = true)
@Composable
private fun PhoneLight(@PreviewParameter(ScenarioProvider::class) s: MockScenario) = Host(s, dark = false)

@Preview(name = "Phone · dark", device = "spec:width=411dp,height=891dp,dpi=420", showSystemUi = true)
@Composable
private fun PhoneDark(@PreviewParameter(ScenarioProvider::class) s: MockScenario) = Host(s, dark = true)

@Preview(name = "Small phone 360×640", device = "spec:width=360dp,height=640dp,dpi=320", showSystemUi = true)
@Composable
private fun SmallPhone() = Host(MockUi.scenarios.first { it.name == "Full scan running" }, dark = false)

@Preview(name = "Large text 1.3×", device = "spec:width=393dp,height=852dp,dpi=440", fontScale = 1.3f, showSystemUi = true)
@Composable
private fun LargeText() = Host(MockUi.scenarios.first { it.name == "Repair ready" }, dark = false)

@Preview(name = "Phone landscape", device = "spec:width=891dp,height=411dp,dpi=420", showSystemUi = true)
@Composable
private fun Landscape() = Host(MockUi.scenarios.first { it.name == "Full scan running" }, dark = true)

@Preview(name = "Tablet", device = "spec:width=1280dp,height=800dp,dpi=240", showSystemUi = true)
@Composable
private fun Tablet() = Host(MockUi.scenarios.first { it.name == "Formatting" }, dark = false)

@Preview(name = "Drive details sheet", heightDp = 900)
@Composable
private fun DetailsSheet() {
    UsbRepairTheme(darkTheme = false) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            DriveDetailsContent(MockUi.drive, MockUi.connectedIdle, UsbRepairActions(), onDismiss = {})
        }
    }
}
