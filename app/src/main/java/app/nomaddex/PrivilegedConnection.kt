package app.nomaddex

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import app.nomaddex.privileged.INomadDexService
import app.nomaddex.privileged.NomadDexUserService
import rikka.shizuku.Shizuku

object PrivilegedConnection {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingCallbacks = mutableListOf<(INomadDexService) -> Unit>()
    @Volatile var service: INomadDexService? = null
        private set
    private var binding = false
    private lateinit var args: Shizuku.UserServiceArgs

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val connected = INomadDexService.Stub.asInterface(binder) ?: return
            service = connected
            binding = true
            val callbacks = synchronized(pendingCallbacks) {
                pendingCallbacks.toList().also { pendingCallbacks.clear() }
            }
            callbacks.forEach { callback -> mainHandler.post { callback(connected) } }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            binding = false
        }
    }

    @Synchronized
    fun bind(context: Context, callback: (INomadDexService) -> Unit) {
        service?.let(callback)
        if (service != null) return
        synchronized(pendingCallbacks) { pendingCallbacks += callback }
        if (binding) return

        args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, NomadDexUserService::class.java.name)
        ).tag("nomaddex-privileged-service")
            .processNameSuffix("nomaddex")
            .version(1)
            .daemon(true)
        binding = true
        try {
            Shizuku.bindUserService(args, connection)
        } catch (failure: Exception) {
            binding = false
            synchronized(pendingCallbacks) { pendingCallbacks.clear() }
            throw failure
        }
    }
}
