package io.jadxdroid

import android.content.Context
import android.graphics.Typeface

/** Bundled code font. Some vendors (Xiaomi for one) replace Typeface.MONOSPACE with a proportional font. */
object Fonts {
    private var cached: Typeface? = null

    fun mono(ctx: Context): Typeface = cached
        ?: (runCatching { ctx.applicationContext.resources.getFont(R.font.jetbrains_mono) }.getOrNull() ?: Typeface.MONOSPACE).also { cached = it }
}
