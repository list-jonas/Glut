package dev.listjonas.glut.ui.gallery

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import dev.listjonas.glut.R
import dev.listjonas.glut.media.ExportFormat
import dev.listjonas.glut.ui.BaseRow
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.Sheet
import dev.listjonas.glut.ui.SwitchRow

/** All export formats, each with "save" and "share". */
@Composable
internal fun ExportSheet(overlay: Boolean, onOverlay: (Boolean) -> Unit, onDismiss: () -> Unit, onPick: (format: ExportFormat, share: Boolean) -> Unit) {
    Sheet(stringResource(R.string.gallery_export), onDismiss, expanded = true) {
        SwitchRow(stringResource(R.string.gallery_export_overlay), overlay, onOverlay, stringResource(R.string.gallery_export_overlay_hint))
        RowDivider()
        Format(ExportFormat.JPEG, R.string.gallery_format_jpeg, R.string.gallery_format_jpeg_hint, Icons.Rounded.Image, onPick)
        Format(ExportFormat.PNG, R.string.gallery_format_png, R.string.gallery_format_png_hint, Icons.Rounded.Image, onPick)
        Format(ExportFormat.PDF, R.string.gallery_format_pdf, R.string.gallery_format_pdf_hint, Icons.Rounded.PictureAsPdf, onPick)
        Format(ExportFormat.VALUES, R.string.gallery_format_values, R.string.gallery_format_values_hint, Icons.AutoMirrored.Rounded.ViewList, onPick)
        Format(ExportFormat.MATRIX, R.string.gallery_format_matrix, R.string.gallery_format_matrix_hint, Icons.Rounded.GridOn, onPick)
        Format(ExportFormat.GLUT, R.string.gallery_format_glut, R.string.gallery_format_glut_hint, Icons.Rounded.Whatshot, onPick)
    }
}

@Composable
private fun Format(format: ExportFormat, title: Int, hint: Int, icon: ImageVector, onPick: (ExportFormat, Boolean) -> Unit) {
    val name = stringResource(title)
    BaseRow(name, support = stringResource(hint), icon = icon) {
        IconButton({ onPick(format, false) }) {
            if (format.picture) Icon(Icons.Rounded.PhotoLibrary, stringResource(R.string.gallery_to_library_named, name))
            else Icon(Icons.Rounded.SaveAlt, stringResource(R.string.gallery_save_named, name))
        }
        IconButton({ onPick(format, true) }) { Icon(Icons.Rounded.Share, stringResource(R.string.gallery_share_named, name)) }
    }
}
