package com.denartes.nomad.dex.privileged

import android.app.Application
import android.app.Instrumentation
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Looper
import android.os.Process
import java.lang.reflect.Constructor
import java.lang.reflect.Field

/**
 * Modified from ScrcpyDeX v2.1.1's Apache-2.0 app_process workaround.
 * It supplies the minimal ActivityThread state expected by Samsung display APIs.
 */
internal object ShellEnvironment {
    private const val SHELL_PACKAGE = "com.android.shell"
    private var inputContext: Context? = null
    private var inputContextFailure: Throwable? = null

    fun apply() {
        if (Looper.myLooper() == null) Looper.prepare()
        val activityThreadClass = Class.forName("android.app.ActivityThread")
        val thread = activityThreadClass.getDeclaredConstructor().accessibleInstance()
        activityThreadClass.declaredField("sCurrentActivityThread").set(null, thread)
        activityThreadClass.declaredField("mSystemThread").setBoolean(thread, true)

        if (Build.VERSION.SDK_INT >= 31) {
            runCatching {
                val internal = Class.forName("android.app.ActivityThreadInternal")
                val controller = Class.forName("android.app.ConfigurationController")
                    .getDeclaredConstructor(internal)
                    .accessibleInstance(thread)
                activityThreadClass.declaredField("mConfigurationController").set(thread, controller)
            }
        }

        runCatching {
            val bindDataClass = Class.forName("android.app.ActivityThread\$AppBindData")
            val bindData = bindDataClass.getDeclaredConstructor().accessibleInstance()
            val info = ApplicationInfo().apply { packageName = SHELL_PACKAGE }
            bindDataClass.declaredField("appInfo").set(bindData, info)
            activityThreadClass.declaredField("mBoundApplication").set(thread, bindData)
        }

        runCatching {
            val context = object : ContextWrapper(null) {
                override fun getPackageName() = SHELL_PACKAGE
                override fun getOpPackageName() = SHELL_PACKAGE
            }
            val application = Instrumentation.newApplication(Application::class.java, context)
            activityThreadClass.declaredField("mInitialApplication").set(thread, application)
        }
        runCatching {
            val systemContext = activityThreadClass.getDeclaredMethod("getSystemContext")
                .apply { isAccessible = true }
                .invoke(thread) as Context
            inputContext = object : ContextWrapper(systemContext) {
                override fun getPackageName(): String = SHELL_PACKAGE
                override fun getOpPackageName(): String = SHELL_PACKAGE
                override fun getApplicationContext(): Context = this
                override fun getAttributionSource(): AttributionSource =
                    AttributionSource.Builder(Process.SHELL_UID).setPackageName(SHELL_PACKAGE).build()
            }
        }.onFailure {
            inputContextFailure = it
            System.err.println("Nomad DEX could not create privileged input context: $it")
        }
    }

    fun inputManager(): Any =
        inputContext?.getSystemService(Context.INPUT_SERVICE)
            ?: error(
                "Android InputManager is unavailable in the privileged shell context: " +
                    (inputContextFailure?.message ?: "service returned null")
            )

    private fun Class<*>.declaredField(name: String): Field =
        getDeclaredField(name).apply { isAccessible = true }

    private fun <T> Constructor<T>.accessibleInstance(vararg args: Any?): T {
        isAccessible = true
        return newInstance(*args)
    }
}
