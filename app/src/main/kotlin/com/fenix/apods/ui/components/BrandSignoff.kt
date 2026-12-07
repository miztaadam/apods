package com.fenix.apods.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fenix.apods.R
import com.fenix.apods.ui.theme.LocalApodsDarkTheme

/*
 * AppsbyAdam brand marks, from the brand kit (appsbyadam-tokens.css and the logo SVGs). They keep
 * their own neutral ink on every Apods theme: chalk and steel on dark, obsidian ink on light.
 */
private val BrandChalk = Color(0xFFEAEAE6)
private val BrandSteel = Color(0xFF7A7D82)
private val BrandInk = Color(0xFF0A0B0E)
private val BrandSteelOnLight = Color(0xFF6B6E75)

private val BrandDisplay = FontFamily(Font(R.font.inter_black, FontWeight.Black))
private val BrandMono = FontFamily(Font(R.font.jetbrains_mono_regular, FontWeight.Normal))

/**
 * The maker's sign-off at the foot of Settings: the tag mark and "AppsbyAdam" wordmark, with a
 * terminal-style status line carrying the app version, as on the brand kit's full lockup.
 */
@Composable
fun AppsbyAdamSignoff(modifier: Modifier = Modifier) {
    val dark = LocalApodsDarkTheme.current
    val ink = if (dark) BrandChalk else BrandInk
    val steel = if (dark) BrandSteel else BrandSteelOnLight
    val context = LocalContext.current
    val version = remember(context) {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
    }
    val status = if (version.isNullOrBlank()) "[ ok ] apods" else "[ ok ] apods v$version"

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 28.dp, bottom = 12.dp)
            .clearAndSetSemantics {
                contentDescription = "Made by AppsbyAdam. Apods" + (version?.let { " version $it" } ?: "")
            },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Image(
                painter = painterResource(if (dark) R.drawable.ic_appsbyadam_tag else R.drawable.ic_appsbyadam_tag_light),
                contentDescription = null,
                modifier = Modifier.size(30.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = ink)) { append("Apps") }
                    withStyle(SpanStyle(color = steel)) { append("by") }
                    withStyle(SpanStyle(color = ink)) { append("Adam") }
                },
                style = TextStyle(
                    fontFamily = BrandDisplay,
                    fontWeight = FontWeight.Black,
                    fontSize = 20.sp,
                    // The kit sets -0.8 at 40px: -0.02em.
                    letterSpacing = (-0.4).sp
                ),
                maxLines = 1
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = status,
            style = TextStyle(
                fontFamily = BrandMono,
                fontSize = 11.sp,
                // The kit sets 0.8 at 14px: about 0.06em.
                letterSpacing = 0.6.sp,
                color = steel
            ),
            maxLines = 1
        )
    }
}
