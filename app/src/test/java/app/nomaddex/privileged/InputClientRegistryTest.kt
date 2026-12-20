package app.nomaddex.privileged

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket

class InputClientRegistryTest {
    @Test
    fun replacementClientClosesPreviousAndStaleReleaseCannotClearCurrent() {
        ServerSocket(0).use { server ->
            val first = Socket("127.0.0.1", server.localPort)
            server.accept().use { }
            val second = Socket("127.0.0.1", server.localPort)
            server.accept().use { }
            val registry = InputClientRegistry()

            registry.replace(first)
            registry.replace(second)

            assertTrue(first.isClosed)
            assertTrue(registry.isActive(second))
            registry.release(first)
            assertTrue(registry.isActive(second))
            registry.release(second)
            assertFalse(registry.isActive(second))
            second.close()
        }
    }
}
