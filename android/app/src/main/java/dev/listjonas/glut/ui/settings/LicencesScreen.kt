package dev.listjonas.glut.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.listjonas.glut.R
import dev.listjonas.glut.ui.BaseRow
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.ScreenColumn
import dev.listjonas.glut.ui.ScreenFrame
import dev.listjonas.glut.ui.Section

@Composable
fun LicencesScreen() {
    val nav = LocalNav.current
    ScreenFrame(stringResource(R.string.settings_licences), nav::back) { p ->
        ScreenColumn(p) {
            Text(stringResource(R.string.help_licences_intro), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Section(stringResource(R.string.help_apache)) {
                BaseRow("AndroidX, Jetpack Compose, Material 3", support = "The Android Open Source Project, Google LLC")
                RowDivider()
                BaseRow("Material Icons", support = "Google LLC")
                RowDivider()
                BaseRow("Kotlin", support = "JetBrains s.r.o. and Kotlin Programming Language contributors")
                RowDivider()
                BaseRow("kotlinx.coroutines, kotlinx.serialization", support = "JetBrains s.r.o. and contributors")
                RowDivider()
                Legal(APACHE)
            }
            Section(stringResource(R.string.help_mit)) {
                BaseRow("p2pro-rs", support = stringResource(R.string.help_p2pro))
                RowDivider()
                Legal(MIT)
            }
            Text(stringResource(R.string.help_independent), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Legal(text: String) = SelectionContainer {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        text.split("\n\n").forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

// Licence texts are legal quotations and stay in their original language.
private const val APACHE = "Licensed under the Apache License, Version 2.0 (the \"License\"); you may not use these files except in compliance with the License. You may obtain a copy of the License at\n\n" +
    "https://www.apache.org/licenses/LICENSE-2.0\n\n" +
    "Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an \"AS IS\" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. " +
    "See the License for the specific language governing permissions and limitations under the License."

private const val MIT = "Copyright (c) 2026 Michael Büsch\nCopyright of the original p2pro-live application: Copyright (c) 2024 Klaus Schwarzburg\nCopyright of the original P2Pro-Viewer application: Copyright (c) 2023 LeoDJ\n\n" +
    "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the \"Software\"), to deal in the Software without restriction, " +
    "including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:\n\n" +
    "The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.\n\n" +
    "THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. " +
    "IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE."
