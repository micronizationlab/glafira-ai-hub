package com.micronizationlab.glafira

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Shared Android implementation of the owner-approved GLAFIRA visual direction:
 * light-gray/white structure from the 18 November proposal, refined with the
 * ICQ 2003 identity and restrained Apple/macOS gloss from 25 November.
 *
 * Keep the palette semantic. Platform-specific implementations consume the same
 * meanings but may use native controls and platform-appropriate dimensions.
 */
internal object GlafiraPalette {
    val brand = Color(0xFF78B83A)
    val action = Color(0xFF3E6F20)
    val onAction = Color(0xFFFFFFFF)
    val canvas = Color(0xFFF3F6F0)
    val panel = Color(0xFFFFFFFF)
    val groupHeader = Color(0xFFE8F1E4)
    val raised = Color(0xFFFFFFFF)
    val textPrimary = Color(0xFF182019)
    val textSecondary = Color(0xFF59645B)
    val border = Color(0xFFDCE4DA)
    val controlOutline = Color(0xFF657365)
    val focus = Color(0xFF245EAA)
    val success = Color(0xFF238343)
    val warning = Color(0xFFA96708)
    val danger = Color(0xFFB4232C)
    val info = Color(0xFF2868B2)
}

@Composable
internal fun GlafiraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = GlafiraPalette.action,
            onPrimary = GlafiraPalette.onAction,
            secondary = GlafiraPalette.brand,
            onSecondary = GlafiraPalette.textPrimary,
            tertiary = GlafiraPalette.action,
            onTertiary = GlafiraPalette.onAction,
            background = GlafiraPalette.canvas,
            onBackground = GlafiraPalette.textPrimary,
            surface = GlafiraPalette.panel,
            onSurface = GlafiraPalette.textPrimary,
            surfaceVariant = Color(0xFFEDF2E9),
            onSurfaceVariant = GlafiraPalette.textSecondary,
            outline = GlafiraPalette.controlOutline,
            error = GlafiraPalette.danger,
            onError = Color.White
        ),
        shapes = Shapes(
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(14.dp),
            large = RoundedCornerShape(20.dp)
        ),
        content = content
    )
}

// Compatibility aliases used by existing screens; all values resolve to semantic tokens.
internal val Bg = GlafiraPalette.canvas
internal val Gr = GlafiraPalette.action
internal val GrD = GlafiraPalette.panel
internal val Tx = GlafiraPalette.textSecondary
internal val Line = GlafiraPalette.border
internal val Red = GlafiraPalette.danger
internal val XpBlue = GlafiraPalette.action
