package com.office.app

import android.app.Application
import androidx.test.runner.AndroidJUnitRunner
import kotlinx.coroutines.runBlocking

/**
 * Runs the UI tests with the welcome tour already seen, so it does not cover the screens they test.
 * [WelcomeTourTest] turns it back on for itself.
 */
class InkwellTestRunner : AndroidJUnitRunner() {
    override fun callApplicationOnCreate(app: Application) {
        super.callApplicationOnCreate(app)
        runBlocking { (app as OfficeApp).container.settings.setTourSeen(true) }
    }
}
