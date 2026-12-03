package app.clahome.system

import android.media.AudioManager
import app.clahome.core.Packages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The music claim: CLA Home tells the stock launcher it is the last music app (so the wake reopens nothing) only for
 * real third-party music apps, only while that app still plays, never during a call; and it remembers the app for
 * the background resume.
 */
@RunWith(RobolectricTestRunner::class)
class MediaClaimTest {

    @Test
    fun claimsThirdPartyMusicAppsOnly() {
        assertTrue(MediaClaimRules.claimable(Packages.SPOTIFY))
        assertTrue(MediaClaimRules.claimable(Packages.YT_MUSIC))
        for (pkg in listOf(null, "", Packages.SELF, Packages.STOCK_LAUNCHER, Packages.ZLINK, Packages.BT_AUDIO, Packages.WAZE, Packages.GOOGLE_MAPS, "com.touchus.radio", "com.unibroad.voiceassistant")) {
            assertFalse("not $pkg", MediaClaimRules.claimable(pkg))
        }
    }

    @Test
    fun sendsOnlyWhileTheSameAppStillPlaysAndNoCall() {
        assertTrue(MediaClaimRules.shouldSend(Packages.SPOTIFY, Packages.SPOTIFY, callActive = false))
        assertFalse("paused meanwhile", MediaClaimRules.shouldSend(Packages.SPOTIFY, null, callActive = false))
        assertFalse("another app now", MediaClaimRules.shouldSend(Packages.SPOTIFY, Packages.YT_MUSIC, callActive = false))
        assertFalse("the stock receiver mutes music during a call", MediaClaimRules.shouldSend(Packages.SPOTIFY, Packages.SPOTIFY, callActive = true))
    }

    @Test
    fun theMessageIsTheStockAudioFocusOneNamingUs() {
        val m = MediaClaimRules.message()
        assertEquals("com.unibroad.AudioFocus", m.action)
        assertEquals(Packages.STOCK_LAUNCHER, m.`package`)
        assertEquals(Packages.SELF, m.getStringExtra("pkgName"))
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, m.getIntExtra("durationHint", -1))
        assertEquals(0, m.getIntExtra("status", -1))
    }

    @Test
    fun asksForTheBluetoothSoundWhenThePhonePlays() {
        assertTrue(MediaClaimRules.wantsBtSound(Packages.BT_AUDIO, Packages.BT_AUDIO, callActive = false))
        assertFalse("stopped meanwhile", MediaClaimRules.wantsBtSound(Packages.BT_AUDIO, null, callActive = false))
        assertFalse("not the phone", MediaClaimRules.wantsBtSound(Packages.SPOTIFY, Packages.SPOTIFY, callActive = false))
        assertFalse("a call owns the Bluetooth audio", MediaClaimRules.wantsBtSound(Packages.BT_AUDIO, Packages.BT_AUDIO, callActive = true))
        val m = MediaClaimRules.btSoundMessage()
        assertEquals("zlink.btsound.request", m.action)
        assertEquals(Packages.STOCK_LAUNCHER, m.`package`)
    }

    @Test
    fun remembersTheClaimedApp() {
        val context = RuntimeEnvironment.getApplication()
        MediaAppStarter.remember(context, Packages.SPOTIFY)
        assertEquals(Packages.SPOTIFY, MediaAppStarter.lastClaimed(context))
    }
}
