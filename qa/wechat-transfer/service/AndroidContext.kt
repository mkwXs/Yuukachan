package android.content

import android.app.KeyguardManager
import android.os.PowerManager

open class Context {
    val applicationContext: Context get() = this
    val packageName = "com.smartledger.prototype"
    val keyguardManager = KeyguardManager()
    val powerManager = PowerManager()

    fun <T : Any> getSystemService(serviceClass: Class<T>): T? {
        val service: Any = when (serviceClass) {
            KeyguardManager::class.java -> keyguardManager
            PowerManager::class.java -> powerManager
            else -> return null
        }
        return serviceClass.cast(service)
    }
}

class Intent
