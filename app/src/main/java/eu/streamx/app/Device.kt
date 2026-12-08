package eu.streamx.app

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.runtime.staticCompositionLocalOf

enum class FormFactor { TV, TABLET, PHONE }

fun detectFormFactor(ctx: Context): FormFactor {
    val uiMode = ctx.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
    if (uiMode == Configuration.UI_MODE_TYPE_TELEVISION) return FormFactor.TV
    if (ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) &&
        !ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    ) return FormFactor.TV
    val sw = ctx.resources.configuration.smallestScreenWidthDp
    return if (sw >= 600) FormFactor.TABLET else FormFactor.PHONE
}

/** Les téléchargements hors connexion sont activés uniquement sur smartphone et tablette (jamais sur TV). */
fun supportsOfflineDownloads(ctx: Context): Boolean = detectFormFactor(ctx) != FormFactor.TV

val LocalFormFactor = staticCompositionLocalOf { FormFactor.TV }
val LocalIsTouch = staticCompositionLocalOf { false }
val LocalIsCompact = staticCompositionLocalOf { false }
