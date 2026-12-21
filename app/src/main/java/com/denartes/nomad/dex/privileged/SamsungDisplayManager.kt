package com.denartes.nomad.dex.privileged

import android.view.Surface
import android.hardware.display.VirtualDisplay
import com.denartes.nomad.dex.DisplayCandidate
import java.lang.reflect.Modifier

internal class SamsungDisplayManager {
    private val global: Any by lazy {
        val type = Class.forName("android.hardware.display.DisplayManagerGlobal")
        type.getDeclaredMethod("getInstance").invoke(null)
            ?: error("Android returned no DisplayManagerGlobal instance")
    }

    fun displays(): List<DisplayCandidate> {
        val type = global.javaClass
        val ids = type.getMethod("getDisplayIds").invoke(global) as IntArray
        val getInfo = type.getMethod("getDisplayInfo", Int::class.javaPrimitiveType)
        return ids.toList().mapNotNull { id ->
            val info = getInfo.invoke(global, id) ?: return@mapNotNull null
            val infoType = info.javaClass
            fun field(name: String) = infoType.getDeclaredField(name).apply { isAccessible = true }
            DisplayCandidate(
                id = id,
                name = runCatching { field("name").get(info) as? String }.getOrNull().orEmpty(),
                width = runCatching { field("logicalWidth").getInt(info) }.getOrDefault(0),
                height = runCatching { field("logicalHeight").getInt(info) }.getOrDefault(0)
            )
        }
    }

    fun uniqueId(displayId: Int): String? {
        val type = global.javaClass
        val info = type.getMethod("getDisplayInfo", Int::class.javaPrimitiveType)
            .invoke(global, displayId) ?: return null
        return runCatching {
            info.javaClass.getDeclaredField("uniqueId").apply { isAccessible = true }
                .get(info) as? String
        }.getOrNull()?.takeIf(String::isNotBlank)
    }

    fun connectWirelessDex(callback: Any?) {
        val binder = Class.forName("android.os.ServiceManager")
            .getDeclaredMethod("getService", String::class.java)
            .invoke(null, "display") as android.os.IBinder
        val stub = Class.forName("android.hardware.display.IDisplayManager\$Stub")
        val manager = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
        val connect = manager.javaClass.methods.firstOrNull {
            it.name == "connectWifiDisplayWithConfig" && it.parameterTypes.size == 2
        } ?: error("Samsung Wireless DeX API is unavailable on this device")

        val builderType = Class.forName("android.hardware.display.SemWifiDisplayConfig\$Builder")
        val builder = builderType.getDeclaredConstructor().newInstance()
        builderType.getMethod(
            "setApConnection",
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java
        ).invoke(builder, "127.0.0.1", "7236", "ScrcpyDeX", "00:11:22:33:44:55")
        builderType.getMethod("setMode", Int::class.javaPrimitiveType).invoke(builder, 2)
        val config = builderType.getMethod("build").invoke(builder)
        connect.invoke(manager, config, callback)
    }

    fun disconnectWirelessDisplay() {
        val binder = Class.forName("android.os.ServiceManager")
            .getDeclaredMethod("getService", String::class.java)
            .invoke(null, "display") as android.os.IBinder
        val stub = Class.forName("android.hardware.display.IDisplayManager\$Stub")
        val manager = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
        manager.javaClass.getMethod("disconnectWifiDisplay").invoke(manager)
    }

    fun mirror(displayId: Int, surface: Surface, width: Int, height: Int): VirtualDisplay {
        val displayManager = Class.forName("android.hardware.display.DisplayManager")
        val method = displayManager.getMethod(
            "createVirtualDisplay",
            String::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Surface::class.java
        )
        check(Modifier.isStatic(method.modifiers)) {
            "The hidden display-mirroring overload is not available on this Android build"
        }
        return method.invoke(null, "Nomad DEX", width, height, displayId, surface) as VirtualDisplay
    }
}
