package it.riri.thermostat.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** Warm orange used for "heating" regardless of the dynamic (wallpaper) palette. */
val HeatingOrange = Color(0xFFF57C00)
val HeatingOrangeLight = Color(0xFFFFB74D)

private val LightFallback = lightColorScheme(primary = Color(0xFFB85C00), secondary = Color(0xFF8D5E3A))
private val DarkFallback = darkColorScheme(primary = HeatingOrangeLight, secondary = Color(0xFFE0B697))

@Composable
fun RiriTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkFallback
        else -> LightFallback
    }
    MaterialTheme(colorScheme = colors, content = content)
}
