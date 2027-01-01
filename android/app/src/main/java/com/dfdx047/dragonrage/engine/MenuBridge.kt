package com.dfdx047.dragonrage.engine

/**
 * The touch menu's line to the engine (functions in libmain.so, src/main/cpp/loader.c, which call the engine's
 * Ui_Nm*: port/src/gs/ui_android.inc; Budokai Tenkaichi 4: port/bt4/host/bt4_main.cpp). Keys are the names of
 * bt3_settings.txt. Every call is safe without an engine: it answers the default.
 */
object MenuBridge {
    @JvmStatic external fun nativeOpen(open: Boolean): Boolean
    @JvmStatic external fun nativeGen(): Int
    @JvmStatic external fun nativeGet(key: String, def: Int): Int
    @JvmStatic external fun nativeSet(key: String, value: Int)
    @JvmStatic external fun nativeText(key: String): String
    @JvmStatic external fun nativeAction(action: Int)

    const val ACTION_RESUME = 1
    const val ACTION_QUIT = 2
    const val ACTION_PAD_BUTTONS = 3
    /** ACTION_MOD_PAGE + i: the game's window on Tag Team page i (the names: text("mod_pages"), one a line). */
    const val ACTION_MOD_PAGE = 100

    fun open(open: Boolean): Boolean = runCatching { nativeOpen(open) }.getOrDefault(false)
    fun gen(): Int = runCatching { nativeGen() }.getOrDefault(-1)
    fun get(key: String, def: Int): Int = runCatching { nativeGet(key, def) }.getOrDefault(def)
    fun set(key: String, value: Int) { runCatching { nativeSet(key, value) } }
    fun text(key: String): String = runCatching { nativeText(key) }.getOrDefault("")
    fun action(action: Int) { runCatching { nativeAction(action) } }
}
