package com.dshbox.app.ui.theme

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AppKeepAliveState] 三项保活开关的读写与默认值。
 *
 * 纯 JVM 口径：Context 以内存桩（`getSharedPreferences` 返回进程内
 * [MutableSharedPreferences]）替换持久层，语义与真实 SharedPreferences
 * 等价——`load` 读、`setXxx` 写，同一份 prefs 读写往返；「重启后读回」
 * 用「换一个新 Context 指向同一 prefs 存储 + 重新 load」表达，等价于
 * 进程重启后的 DshApp.onCreate。与 [AppDshBehaviorStateTest] 同构
 * （复用 [StubContext]）。
 *
 * 默认口径：保活类能力把选择权完全交给用户——三项**全部默认关**，
 * 且互不联动（任一项的写入不得影响其余项的现值或持久化键）。
 */
class AppKeepAliveStateTest {

    /** 进程内 SharedPreferences 桩：真实读写语义（getBoolean/putBoolean/apply）。 */
    private class MutableSharedPreferences : SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        private val listeners = mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()

        override fun getBoolean(key: String, defValue: Boolean): Boolean =
            values[key] as Boolean? ?: defValue

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
                values[key] = value
                return this
            }

            override fun apply() { /* 内存桩：即时落盘 */ }
            override fun commit(): Boolean = true
            override fun remove(key: String): SharedPreferences.Editor {
                values.remove(key)
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                values.clear()
                return this
            }

            override fun putString(key: String, value: String?): SharedPreferences.Editor {
                values[key] = value
                return this
            }

            override fun putStringSet(key: String, value: Set<String>?): SharedPreferences.Editor {
                values[key] = value
                return this
            }

            override fun putInt(key: String, value: Int): SharedPreferences.Editor {
                values[key] = value
                return this
            }

            override fun putLong(key: String, value: Long): SharedPreferences.Editor {
                values[key] = value
                return this
            }

            override fun putFloat(key: String, value: Float): SharedPreferences.Editor {
                values[key] = value
                return this
            }
        }

        override fun contains(key: String): Boolean = values.containsKey(key)
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String, defValue: String?): String? = values[key] as String? ?: defValue
        override fun getStringSet(key: String, defValue: Set<String>?): Set<String>? = values[key] as Set<String>? ?: defValue
        override fun getInt(key: String, defValue: Int): Int = values[key] as Int? ?: defValue
        override fun getLong(key: String, defValue: Long): Long = values[key] as Long? ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = values[key] as Float? ?: defValue
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listeners.add(listener)
        }

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listeners.remove(listener)
        }
    }

    /**
     * 只覆写 `getSharedPreferences` 的最小 Context 桩（[StubContext] 把其余
     * 成员全拒绝）：整个 prefs 存储在同进程内共享，等价真实
     * SharedPreferences 的持久语义。
     */
    private class MemoryPrefsContext(
        private val storage: MutableMap<String, MutableSharedPreferences>,
    ) {
        val context: Context = StubContext().apply {
            prefsProvider = { name, _ -> storage.getOrPut(name) { MutableSharedPreferences() } }
        }
    }

    private val storage = mutableMapOf<String, MutableSharedPreferences>()

    private fun freshContext(): Context = MemoryPrefsContext(storage).context

    /** 默认值口径：三项保活开关全部默认关。 */
    @Test
    fun defaultsAreAllOff() {
        AppKeepAliveState.load(freshContext())
        assertFalse(AppKeepAliveState.keepScreenOn)
        assertFalse(AppKeepAliveState.floatingBall)
        assertFalse(AppKeepAliveState.wakeLockWhileDshRunning)
    }

    /** 写入后重新 load（等价重启）读回写入值：三项各自读写往返。 */
    @Test
    fun writesRoundTripThroughTheSamePrefs() {
        AppKeepAliveState.load(freshContext())
        AppKeepAliveState.setKeepScreenOn(freshContext(), true)
        AppKeepAliveState.setFloatingBall(freshContext(), true)
        AppKeepAliveState.setWakeLockWhileDshRunning(freshContext(), true)

        // 重新 load（等价重启）：持久层读回的是写入值，由 load 把 object 单例
        // 的现值刷回持久层（object 的 private set 只允许 load/setter 改写）。
        AppKeepAliveState.load(freshContext())
        assertTrue(AppKeepAliveState.keepScreenOn)
        assertTrue(AppKeepAliveState.floatingBall)
        assertTrue(AppKeepAliveState.wakeLockWhileDshRunning)
    }

    /** 没有任何写入时 load 保持默认值（不抛异常、不翻转语义）。 */
    @Test
    fun loadWithEmptyStorageKeepsDefaults() {
        AppKeepAliveState.load(freshContext())
        assertFalse(AppKeepAliveState.keepScreenOn)
        assertFalse(AppKeepAliveState.floatingBall)
        assertFalse(AppKeepAliveState.wakeLockWhileDshRunning)
    }

    /** 写回写入值与持久层一致：三项键名固定不漂移（读取方按键对账）。 */
    @Test
    fun persistedKeysAreStable() {
        AppKeepAliveState.load(freshContext())
        AppKeepAliveState.setKeepScreenOn(freshContext(), true)
        AppKeepAliveState.setFloatingBall(freshContext(), true)
        AppKeepAliveState.setWakeLockWhileDshRunning(freshContext(), true)
        val prefs = storage.getValue("app_settings")
        assertEquals(true, prefs.getBoolean("keep_alive_keep_screen_on", false))
        assertEquals(true, prefs.getBoolean("keep_alive_floating_ball", false))
        assertEquals(true, prefs.getBoolean("keep_alive_wake_lock_while_dsh", false))
    }

    /** 单独设置任一项不影响其余三项：互不联动的插拔口径。 */
    @Test
    fun settersAreIndependent() {
        AppKeepAliveState.load(freshContext())
        AppKeepAliveState.setFloatingBall(freshContext(), true)
        assertTrue(AppKeepAliveState.floatingBall)
        assertFalse(AppKeepAliveState.keepScreenOn)
        assertFalse(AppKeepAliveState.wakeLockWhileDshRunning)
        AppKeepAliveState.setWakeLockWhileDshRunning(freshContext(), true)
        assertTrue(AppKeepAliveState.floatingBall)
        assertTrue(AppKeepAliveState.wakeLockWhileDshRunning)
        assertFalse(AppKeepAliveState.keepScreenOn)
        val prefs = storage.getValue("app_settings")
        // 持久层同样只落被写键，未写键不出现。
        assertEquals(true, prefs.getBoolean("keep_alive_floating_ball", false))
        assertEquals(true, prefs.getBoolean("keep_alive_wake_lock_while_dsh", false))
        assertEquals(false, prefs.getBoolean("keep_alive_keep_screen_on", false))
    }
}
