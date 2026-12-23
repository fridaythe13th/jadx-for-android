package io.jadxdroid

import android.app.Application
import java.io.File

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        // leftovers of a previous process
        File(cacheDir, "work").deleteRecursively()
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
