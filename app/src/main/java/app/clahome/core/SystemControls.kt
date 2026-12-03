package app.clahome.core

/**
 * Head-unit controls that need system know-how beyond a plain stock broadcast (implemented in system/).
 *
 * Why this exists: the stock launcher's menu commands (`main_setting`, `main_phone`, `media_bluetoothmusic`,
 * `main_instrument`) are handled by `MainService` as VOICE_WAKEUP_MENU, which first injects KEYCODE_HOME and
 * then opens the page inside the stock `Launcher` activity. With CLA Home as the default HOME, that HOME key
 * brings OUR screen to the front, so the stock page opens invisibly behind it. [openStockScreen] sends the
 * command and then brings the stock `Launcher` (singleTask) in front once the page is open.
 */
interface SystemControls {
    /**
     * Opens a stock launcher page that has its own UI ([StockMenu.SETTINGS], [StockMenu.PHONE],
     * [StockMenu.BT_MUSIC], [StockMenu.INSTRUMENT]) in front of our HOME. Other menus are sent as-is.
     */
    fun openStockScreen(menu: StockMenu)

    /**
     * Stock sound settings (bass, treble, balance, fader; docs/REQUIREMENTS.md B13). The stock firmware has no
     * direct command for its sound page, so this opens the stock settings menu, whose "Sound effects" entry
     * holds them.
     */
    fun openSoundSettings() = openStockScreen(StockMenu.SETTINGS)

    /**
     * Backlight off through the stock `main_close_screen` MCU command (B14). A touch (stock touch driver), or
     * any wheel or knob input seen by CLA Home, turns it back on.
     */
    fun screenOff()

    /** CarPlay (ZLink) is installed and not hidden, so the Apps tile can open it (B12). */
    fun isCarPlayAvailable(): Boolean

    /**
     * Opens CarPlay (ZLink) because the user tapped it (B12). Returns false when it is hidden or missing.
     * ZLink bringing itself up right after a phone connects, without a tap, is sent back behind our HOME.
     */
    fun openCarPlay(): Boolean

    /** Wi-Fi, mobile data and the phone's Bluetooth for the Home quick-controls panel. Inert unless overridden. */
    val quickToggles: QuickToggles get() = QuickToggles.None

    /** Inert implementation for fakes and previews. */
    object None : SystemControls {
        override fun openStockScreen(menu: StockMenu) = Unit
        override fun screenOff() = Unit
        override fun isCarPlayAvailable(): Boolean = false
        override fun openCarPlay(): Boolean = false
    }
}
