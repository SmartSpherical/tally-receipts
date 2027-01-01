package app.tally.receipts.ads

import android.app.Activity
import android.content.Context
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.tally.receipts.BuildConfig
import com.google.android.gms.ads.*
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlin.concurrent.thread

/** A full-screen ad is due after every this many saved receipts. */
const val RECEIPTS_PER_AD = 3

fun fullScreenAdDue(receiptsSinceAd: Int) = receiptsSinceAd >= RECEIPTS_PER_AD

/**
 * A banner at the end of a few screens, never where someone is typing or checking a receipt, and a full-screen ad after every third saved receipt.
 * Nothing loads until any consent question the law requires has been answered.
 * Ad requests carry nothing from receipts or spreadsheets.
 */
class Ads(private val activity: Activity) {
    private val prefs = activity.getSharedPreferences("tally", 0)
    private val consent = UserMessagingPlatform.getConsentInformation(activity)
    private var beginning = false
    private var loading = false
    private var fullScreen: InterstitialAd? = null
    private val banners = mutableMapOf<String, Banner>()

    private var ready by mutableStateOf(false)
    /** True once ads have been paid away. */
    private var off by mutableStateOf(false)
    private var started = false

    /** One screen's banner. Each has its own, as a view can't be in two screens while one slides over the other. */
    class Banner {
        var height by mutableStateOf<Dp>(0.dp); internal set
        var view by mutableStateOf<AdView?>(null); internal set
        internal var requested = false
        internal fun clear() { view?.destroy(); view = null; height = 0.dp; requested = false }
    }
    fun banner(place: String) = banners.getOrPut(place, ::Banner)

    /** Whether the law asks for a way to change the consent answer later; the menu then offers it. */
    var privacyChoices by mutableStateOf(false); private set

    /** Called whenever it's known whether ads have been removed. Someone who has paid gets no ad or consent form at all. */
    fun update(removed: Boolean) {
        off = removed
        if (removed) { destroy(); privacyChoices = false }
        else if (!started) { started = true; start() } else if (ready) loadFullScreen()
    }

    private fun start() {
        val finish = {
            privacyChoices = !off && consent.privacyOptionsRequirementStatus == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
            if (consent.canRequestAds()) begin()
        }
        consent.requestConsentInfoUpdate(activity, ConsentRequestParameters.Builder().build(),
            { UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { finish() } }, { finish() })
        // An answer from an earlier visit still counts while this one is being checked.
        if (consent.canRequestAds()) begin()
    }

    fun showPrivacyChoices() = UserMessagingPlatform.showPrivacyOptionsForm(activity) {}

    private fun begin() {
        if (beginning || off) return
        beginning = true
        // Off the main thread, as starting the ad system can hold up the screen.
        val context: Context = activity.applicationContext
        thread(name = "ads-start") {
            MobileAds.initialize(context) { activity.runOnUiThread { if (!activity.isDestroyed) { ready = true; loadFullScreen() } } }
        }
    }

    /** Loads a screen's banner once, for the width it will fill. Takes no space until an ad arrives. */
    fun load(banner: Banner, widthDp: Int) {
        if (!ready || off || banner.requested) return
        banner.requested = true
        val size = AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, widthDp)
        banner.view = AdView(activity).apply {
            setAdSize(size)
            adUnitId = BuildConfig.AD_BANNER
            adListener = object : AdListener() {
                override fun onAdLoaded() { banner.height = size.height.dp }
                // With no ad to show, leave no gap, and try again the next time the screen is opened.
                override fun onAdFailedToLoad(error: LoadAdError) { if (banner.height == 0.dp) banner.clear() }
            }
            loadAd(AdRequest.Builder().build())
        }
    }

    val canShowBanner get() = ready && !off

    private fun loadFullScreen() {
        if (!ready || off || loading || fullScreen != null) return
        loading = true
        InterstitialAd.load(activity, BuildConfig.AD_INTERSTITIAL, AdRequest.Builder().build(), object : InterstitialAdLoadCallback() {
            override fun onAdLoaded(ad: InterstitialAd) { loading = false; if (!off) fullScreen = ad }
            override fun onAdFailedToLoad(error: LoadAdError) { loading = false }
        })
    }

    /**
     * Counts a receipt that is already safely saved, then shows the ad if it's due. If no ad is
     * loaded, nothing waits: the count stays and the next saved receipt tries again.
     */
    fun receiptSaved() {
        if (off) return
        val count = prefs.getInt(COUNT, 0) + 1
        prefs.edit { putInt(COUNT, count) }
        val ad = fullScreen
        if (!fullScreenAdDue(count) || ad == null || activity.isFinishing) return loadFullScreen()
        fullScreen = null
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdShowedFullScreenContent() { prefs.edit { putInt(COUNT, 0) } }
            override fun onAdDismissedFullScreenContent() = loadFullScreen()
            override fun onAdFailedToShowFullScreenContent(error: AdError) = loadFullScreen()
        }
        ad.show(activity)
    }

    fun destroy() { banners.values.forEach { it.clear() }; fullScreen = null }

    private companion object { const val COUNT = "receiptsSinceAd" }
}

/**
 * Goes at the end of a screen, well clear of anything that can be tapped, so nobody hits an ad by mistake.
 * The gap is always there, as a list never loads an item with no height.
 */
@Composable
fun BannerAd(ads: Ads, place: String) = BoxWithConstraints(Modifier.padding(top = 48.dp)) {
    val width = maxWidth.value.toInt(); val banner = ads.banner(place)
    val visible = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(ads.canShowBanner, visible) { if (visible) ads.load(banner, width) }
    val view = banner.view
    if (view != null && banner.height > 0.dp) {
        DisposableEffect(view, visible) { if (visible) view.resume() else view.pause(); onDispose { view.pause() } }
        key(view) { AndroidView({ (view.parent as? android.view.ViewGroup)?.removeView(view); view }, Modifier.fillMaxWidth().height(banner.height)) }
    }
}
