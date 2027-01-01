package com.lotus.homedrop

import android.content.Context
import org.junit.After
import org.junit.Before
import org.robolectric.RuntimeEnvironment

/** Robolectric provides no AndroidKeyStore. This substitution exists in test bytecode only. */
open class TestPreferences {
    private val cache
        get() =
            Class.forName("com.lotus.homedrop.StoreKt").getDeclaredField("opened").apply {
                isAccessible = true
            }

    @Before
    fun isolateStorage() {
        val p =
            RuntimeEnvironment.getApplication()
                .getSharedPreferences("unit-test", Context.MODE_PRIVATE)
        check(p.edit().clear().commit())
        cache.set(null, p)
    }

    @After
    fun resetStorage() {
        cache.set(null, null)
    }
}
