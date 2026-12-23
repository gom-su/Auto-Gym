package com.example.workoutpoc

import android.util.Log
import androidx.test.internal.runner.junit4.AndroidJUnit4ClassRunner
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.AssumptionViolatedException
import org.junit.runner.Runner
import org.junit.runners.model.FrameworkMethod
import org.junit.runners.model.RunnerBuilder
import org.junit.runners.model.Statement
import java.io.File

/**
 * Keeps the screen and its node tree at the moment a test fails, before its @After closes the app. The device test
 * workflow turns it on for every class with `-e runnerBuilder com.example.workoutpoc.FailureScreenshotBuilder`
 * (scripts/device_tests.py); it changes nothing else, and local runs do not need it.
 */
class FailureScreenshotBuilder : RunnerBuilder() {
    override fun runnerForClass(testClass: Class<*>): Runner = object : AndroidJUnit4ClassRunner(testClass) {
        override fun withBefores(method: FrameworkMethod, target: Any, statement: Statement): Statement {
            val test = super.withBefores(method, target, statement)
            return object : Statement() {
                override fun evaluate() {
                    try { test.evaluate() } catch (failure: Throwable) {
                        if (failure !is AssumptionViolatedException) capture("${testClass.simpleName}.${method.name}")
                        throw failure
                    }
                }
            }
        }
    }

    private fun capture(name: String) = try {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "device-test-failures").apply { mkdirs() }
        UiDevice.getInstance(instrumentation).run {
            takeScreenshot(File(directory, "$name.png"))
            dumpWindowHierarchy(File(directory, "$name.xml"))
        }
    } catch (error: Throwable) {
        // The test's own failure is the one to report.
        Log.w("FailureScreenshot", "No screenshot of $name", error)
        Unit
    }
}
