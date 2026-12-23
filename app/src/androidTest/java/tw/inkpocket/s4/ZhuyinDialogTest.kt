package tw.inkpocket.s4

import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.*
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.NoMatchingViewException
import org.junit.Assert.*
import org.junit.Test
import tw.inkpocket.search.searchDialog

class ZhuyinDialogTest {
    private fun tap(label: String) = onView(withText(label)).perform(click())
    private fun editor(value: String) = onView(isAssignableFrom(EditText::class.java)).check(matches(withText(value)))

    @Test fun traditionalSearch() {
        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            tap(BOOKS)
            tap("搜尋")
            tap("ㄋ"); tap("ㄧ"); tap("ˊ")
            for (i in 0..40) {
                try {
                    onView(withText("倪")).check(matches(isDisplayed()))
                    break
                } catch (e: NoMatchingViewException) {
                    if (i == 40) throw e
                    Thread.sleep(50)
                }
            }
            tap("下頁"); tap("上頁"); tap("倪")
            editor("倪")
            tap("ㄎ"); tap("ㄨ"); tap("ㄤ"); tap("一聲")
            tap("匡"); editor("倪匡")
            tap("搜尋")
            scene.onActivity { assertEquals("倪匡", it.vm.query.value.q) }
        }
    }

    @Test fun largeTextMixedInput() {
        var query: String? = null
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            scene.onActivity { it.searchDialog("找作者", "輸入作者", "作者𨀕") { q -> query = q } }
            onView(withText("退格")).inRoot(isDialog()).perform(click())
            editor("作者")
            tap("清除"); tap("ㄋ"); tap("退格")
            tap("英數"); tap("大寫"); tap("S"); tap("4"); tap("注音")
            editor("S4")
            tap("ㄕ"); tap("ㄨ"); tap("書"); editor("S4書")
            tap("搜尋")
            assertEquals("S4書", query)
            scene.onActivity { it.searchDialog("找作者", "", "") { q -> query = q } }
            onView(withText("取消")).inRoot(isDialog()).perform(click())
            assertEquals("S4書", query)
        }
    }
}
