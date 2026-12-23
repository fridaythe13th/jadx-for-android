package io.jadxdroid

import jadx.api.ICodeInfo
import jadx.core.ProcessClass
import jadx.core.dex.nodes.ClassNode
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.ConcurrentHashMap

/**
 * Lets a scan give up on a class that jadx needs minutes for. JadxAndroidPatch puts [check] into every loop of jadx
 * and sends the calls of ProcessClass.process through [process], so only the work on that one class ends.
 */
object Skip {
    /** An Error, because jadx catches every Exception and would go on with the next step of the same class. */
    class Skipped(cls: ClassNode) : Error("${cls.fullName} was skipped", null, false, false)

    class Work(val cls: ClassNode, val start: Long = System.nanoTime()) {
        val seconds get() = (System.nanoTime() - start) / 1_000_000_000L
    }

    /** What the threads of one scan are working on, and the classes the user does not want to wait for. */
    class Watch {
        internal val skipped: MutableSet<ClassNode> = ConcurrentHashMap.newKeySet()
        internal val stacks = ConcurrentHashMap<Thread, List<Work>>()

        internal fun <T> run(block: () -> T): T {
            current.set(this)
            try {
                return block()
            } finally {
                current.remove()
                stacks.remove(Thread.currentThread())
            }
        }

        /** The class that has kept a thread busy for the longest time. */
        fun slowest(): Work? = stacks.values.mapNotNull { it.lastOrNull() }.filter { it.cls !in skipped }.minByOrNull { it.start }

        fun isRunning(w: Work) = w.cls !in skipped && stacks.values.any { s -> s.any { it.cls === w.cls } }

        fun skip(cls: ClassNode) {
            LogProvider.add("WARN scan: skipped ${cls.fullName}, the user did not want to wait for it")
            skipped += cls
            begin()
        }

        internal fun begin() {
            if (skipped.isNotEmpty()) active += this
            any = active.isNotEmpty()
        }

        /** Call when no thread of the scan is left. Returns the classes that may be half done. */
        internal fun end(): Set<ClassNode> {
            active -= this
            any = active.isNotEmpty()
            return skipped
        }
    }

    private val current = ThreadLocal<Watch>()
    private val active: MutableSet<Watch> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var any = false

    private val processMethod by lazy {
        ProcessClass::class.java.getDeclaredMethod("process", ClassNode::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
    }

    /** True while a running scan has left this class half done. */
    fun isHalfDone(cls: ClassNode) = any && active.any { cls.topParentClass in it.skipped }

    @JvmStatic
    fun check() {
        if (any) checkSkipped()
    }

    private fun checkSkipped() {
        val w = current.get() ?: return
        val cls = w.stacks[Thread.currentThread()]?.lastOrNull()?.cls ?: return
        if (cls in w.skipped) throw Skipped(cls)
    }

    @JvmStatic
    fun process(p: ProcessClass, cls: ClassNode, codegen: Boolean): ICodeInfo? {
        val w = current.get() ?: return call(p, cls, codegen)
        if (cls in w.skipped) return if (codegen) throw Skipped(cls) else null
        val t = Thread.currentThread()
        val outer = w.stacks[t].orEmpty()
        w.stacks[t] = outer + Work(cls)
        try {
            val code = call(p, cls, codegen)
            if (codegen && cls in w.skipped) throw Skipped(cls) // may be half done by another thread: keep it out of the cache
            return code
        } catch (e: Skipped) {
            if (codegen) throw e
            return null // only needed by another class, which can do without it
        } finally {
            w.stacks[t] = outer
        }
    }

    private fun call(p: ProcessClass, cls: ClassNode, codegen: Boolean): ICodeInfo? = try {
        processMethod.invoke(p, cls, codegen) as ICodeInfo?
    } catch (e: InvocationTargetException) {
        throw e.targetException
    }
}
