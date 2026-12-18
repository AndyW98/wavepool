package app.stillwater.ui

import kotlinx.coroutines.CoroutineDispatcher
import java.io.File
import kotlin.coroutines.CoroutineContext

// TEMPORARY diagnostic for #113: logs every Dispatchers.Main access from a thread other than the test thread.
class MainProbe(private val delegate: CoroutineDispatcher, private val label: String) : CoroutineDispatcher() {
    private val testThread = Thread.currentThread()
    @Volatile var phase = "test"
    private fun log(op: String) {
        val t = Thread.currentThread()
        if (t === testThread) return
        val stack = Throwable().stackTrace.drop(2).take(40).joinToString("\n    ") { it.toString() }
        synchronized(File::class.java) {
            File("/tmp/mainprobe.log").appendText("== $label phase=$phase op=$op thread=${t.name}\n    $stack\n")
        }
    }
    override fun isDispatchNeeded(context: CoroutineContext): Boolean { log("isDispatchNeeded"); return delegate.isDispatchNeeded(context) }
    override fun dispatch(context: CoroutineContext, block: Runnable) { log("dispatch"); delegate.dispatch(context, block) }
}
