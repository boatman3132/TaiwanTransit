package com.louishsueh.taiwantransit

import android.app.Application
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.persistence.AppResources
import com.louishsueh.taiwantransit.ui.WordWrap
import kotlin.concurrent.thread

class TaiwanTransitApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppGroup.initialize(this)
        AppResources.opener = { name -> assets.open(name) }
        thread(priority = Thread.MIN_PRIORITY) { WordWrap.prepare() }
    }
}
