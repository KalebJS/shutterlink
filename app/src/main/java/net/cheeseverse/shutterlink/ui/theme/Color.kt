package net.cheeseverse.shutterlink.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

private val Teal = Color(0xFF006A67)
private val TealLight = Color(0xFF4FD8D2)
private val TealContainer = Color(0xFF9CF2EC)
private val OnTealContainer = Color(0xFF00201F)
private val Slate = Color(0xFF4A6361)
private val SlateContainer = Color(0xFFCCE8E5)
private val Amber = Color(0xFF7A5900)
private val AmberLight = Color(0xFFF5BD48)
private val AmberContainer = Color(0xFFFFDEA1)

val LightColors = lightColorScheme(
    primary = Teal,
    onPrimary = Color.White,
    primaryContainer = TealContainer,
    onPrimaryContainer = OnTealContainer,
    secondary = Slate,
    onSecondary = Color.White,
    secondaryContainer = SlateContainer,
    onSecondaryContainer = Color(0xFF051F1E),
    tertiary = Amber,
    onTertiary = Color.White,
    tertiaryContainer = AmberContainer,
    onTertiaryContainer = Color(0xFF271900),
    surface = Color(0xFFF4FBFA),
    background = Color(0xFFF4FBFA),
)

val DarkColors = darkColorScheme(
    primary = TealLight,
    onPrimary = Color(0xFF003735),
    primaryContainer = Color(0xFF004F4D),
    onPrimaryContainer = TealContainer,
    secondary = Color(0xFFB1CCCA),
    onSecondary = Color(0xFF1C3533),
    secondaryContainer = Color(0xFF334B4A),
    onSecondaryContainer = SlateContainer,
    tertiary = AmberLight,
    onTertiary = Color(0xFF412D00),
    tertiaryContainer = Color(0xFF5D4200),
    onTertiaryContainer = AmberContainer,
    surface = Color(0xFF0E1514),
    background = Color(0xFF0E1514),
)
