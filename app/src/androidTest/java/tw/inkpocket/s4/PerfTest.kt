package tw.inkpocket.s4

import android.os.SystemClock.elapsedRealtimeNanos
import android.util.Log
import androidx.core.view.doOnPreDraw
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in benchmark on a populated device. Does not open articles or play media. */
class PerfTest {
    @Test fun navigation() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("perf") == "true")
        val start = elapsedRealtimeNanos()
        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            val ready = CountDownLatch(1)
            scene.onActivity { a ->
                val view = a.window.decorView
                fun checkHome() {
                    if (a.data.news.size > a.rows && a.data.authors.isNotEmpty() && a.data.feeds.any { it.kind == AUDIO }) {
                        view.doOnPreDraw { ready.countDown() }
                        view.invalidate()
                    } else if (!a.isDestroyed) view.postDelayed({ checkHome() }, 20)
                }
                checkHome()
            }
            assertTrue("Need cached news, books and subscriptions", ready.await(20, TimeUnit.SECONDS))
            Log.i("InkPerf", "homeDataMs=" + (elapsedRealtimeNanos() - start) / 1000000)
            Thread.sleep(1500)
            val samples = linkedMapOf<String, MutableList<Long>>()
            fun measure(key: String, action: (MainActivity) -> Unit) {
                val drawn = CountDownLatch(1)
                scene.onActivity { a ->
                    val view = a.window.decorView
                    val begin = elapsedRealtimeNanos()
                    view.doOnPreDraw {
                        val ms = (elapsedRealtimeNanos() - begin) / 1000000
                        samples.getOrPut(key) { mutableListOf() }.add(ms)
                        drawn.countDown()
                    }
                    action(a)
                    view.invalidate()
                }
                assertTrue(drawn.await(4, TimeUnit.SECONDS))
                Thread.sleep(150)
            }
            repeat(9) {
                measure("news") { it.go(NEWS) }
                measure("page") { it.turn!!.invoke(1); assertEquals(1, it.page) }
                measure("audio") { it.go(AUDIO) }
                measure("books") { it.go(BOOKS) }
                measure("more") { it.go(MORE) }
                measure("home") { it.go(HOME) }
            }
            for ((key, values) in samples) Log.i("InkPerf", "$key median=${values.sorted()[4]} values=$values")
        }
    }
}
