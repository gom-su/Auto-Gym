package com.example.workoutpoc

import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner

/**
 * Leaves the files of [DamagedFileDeviceTest] on the device before the application starts, which reads them at once and
 * remembers them: a test only runs after that. It changes nothing for the other classes.
 */
class ColdStartRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle) {
        if (arguments.getString("class").orEmpty().startsWith(DamagedFileDeviceTest::class.java.name)) DamagedFileDeviceTest.prepare(targetContext)
        super.onCreate(arguments)
    }
}
