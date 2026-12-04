package android.os

class Looper private constructor() {
    companion object {
        private val main = Looper()
        @JvmStatic fun getMainLooper(): Looper = main
        @JvmStatic fun myLooper(): Looper = main
    }
}

class Handler(val looper: Looper) {
    private data class Task(val handler: Handler, val action: Runnable, val at: Long)

    fun post(action: Runnable): Boolean = postAtTime(action, SystemClock.uptimeMillis())
    fun postDelayed(action: Runnable, delayMillis: Long): Boolean = postAtTime(action, SystemClock.uptimeMillis() + delayMillis)
    fun postAtTime(action: Runnable, at: Long): Boolean = tasks.add(Task(this, action, at))
    fun removeCallbacks(action: Runnable) {
        tasks.removeAll { it.handler === this && it.action === action }
    }

    companion object {
        private val tasks = mutableListOf<Task>()
        @JvmStatic fun createAsync(looper: Looper): Handler = Handler(looper)

        fun advanceBy(millis: Long) {
            val end = SystemClock.now + millis
            repeat(1_000) {
                val next = tasks.filter { it.at <= end }.minByOrNull(Task::at)
                if (next == null) {
                    SystemClock.now = end
                    return
                }
                tasks.remove(next)
                SystemClock.now = maxOf(SystemClock.now, next.at)
                next.action.run()
            }
            error("Handler did not settle")
        }
    }
}

object SystemClock {
    internal var now = 1_000L
    @JvmStatic fun elapsedRealtime(): Long = now
    @JvmStatic fun uptimeMillis(): Long = now
}

class Build {
    object VERSION {
        @JvmField var SDK_INT = 35
    }
}

class PowerManager(var isInteractive: Boolean = true)
