package tw.inkpocket.s4

import android.content.Context
import android.content.res.Configuration

/** Instrumentation-only host. Never changes the user's system font scale. */
class LargeTextActivity : MainActivity() {
    var preview: HomeData? = null
    override val data: HomeData get() = preview ?: super.data

    override fun attachBaseContext(newBase: Context) {
        val config = Configuration(newBase.resources.configuration)
        config.fontScale = 1.3f
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }
}
