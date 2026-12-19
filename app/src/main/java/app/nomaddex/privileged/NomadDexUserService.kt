package app.nomaddex.privileged

import android.os.IBinder
import android.os.Parcel
import android.view.Surface
import android.hardware.display.VirtualDisplay
import app.nomaddex.DisplayDiscovery
import app.nomaddex.privileged.INomadDexService

class NomadDexUserService : INomadDexService.Stub() {
    private val displayManager = SamsungDisplayManager()
    private val activator = LoopbackDexActivator(displayManager)
    private var desktopDisplayId = -1
    private var mirror: VirtualDisplay? = null
    private var mirrorSurface: Surface? = null

    @Synchronized
    override fun startSession(): String {
        if (desktopDisplayId >= 0) return desktopDisplayId.toString()
        val before = displayManager.displays().map { it.id }.toSet()
        activator.activate()
        try {
            val deadline = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < deadline) {
                val current = displayManager.displays()
                val newCandidates = current.filter { it.id !in before }
                val receiverPresent = current.any {
                    it.name.contains("scrcpydex", ignoreCase = true) ||
                        it.name.contains("wireless receiver", ignoreCase = true)
                }
                val desktop = if (receiverPresent) {
                    DisplayDiscovery.desktopCandidate(newCandidates)
                        ?: DisplayDiscovery.namedDexDesktopCandidate(current)
                } else {
                    null
                }
                if (desktop != null) {
                    desktopDisplayId = desktop.id
                    return desktop.id.toString()
                }
                Thread.sleep(250)
            }
            error("DeX activated, but no unique non-primary desktop display was identified.")
        } catch (failure: Throwable) {
            activator.stop()
            throw failure
        }
    }

    @Synchronized
    override fun stopSession() {
        stopMirroring()
        desktopDisplayId = -1
        activator.stop()
    }

    override fun listDisplays(): String = displayManager.displays().joinToString("\n") {
        "${it.id}|${it.name}|${it.width}x${it.height}"
    }

    @Synchronized
    override fun mirrorDisplay(displayId: Int, surface: Surface, width: Int, height: Int) {
        require(displayId != 0 && displayId == desktopDisplayId) {
            "Refusing to mirror a display other than the identified DeX desktop"
        }
        stopMirroring()
        mirror = displayManager.mirror(displayId, surface, width, height)
        mirrorSurface = surface
    }

    @Synchronized
    override fun stopMirroring() {
        mirror?.release()
        mirror = null
        mirrorSurface?.release()
        mirrorSurface = null
    }

    override fun asBinder(): IBinder = this

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == DESTROY_TRANSACTION) {
            stopSession()
            System.exit(0)
            return true
        }
        return super.onTransact(code, data, reply, flags)
    }

    private companion object {
        const val DESTROY_TRANSACTION = 16777115
    }
}
