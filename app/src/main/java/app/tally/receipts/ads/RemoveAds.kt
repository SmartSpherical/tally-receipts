package app.tally.receipts.ads

import android.app.Activity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.android.billingclient.api.*
import com.android.billingclient.api.BillingClient.BillingResponseCode

/**
 * The one-time "Remove ads" purchase. Google Play takes the payment and remembers who has bought it,
 * so it comes back by itself on a new phone with the same Google account.
 */
class RemoveAds(private val activity: Activity, private val say: (String) -> Unit) {
    private val prefs = activity.getSharedPreferences("tally", 0)
    private var product: ProductDetails? = null

    /** Remembered, so someone who has paid never sees an ad while offline. */
    var owned by mutableStateOf(prefs.getBoolean(OWNED, false)); private set
    /** In the buyer's own currency, or null when it can't be bought right now. */
    var price by mutableStateOf<String?>(null); private set

    private val billing = BillingClient.newBuilder(activity.applicationContext)
        .setListener { result, purchases -> onMain { bought(result, purchases.orEmpty()) } }
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    fun start() = billing.startConnection(object : BillingClientStateListener {
        override fun onBillingSetupFinished(result: BillingResult) { if (result.ok) onMain { check(); loadPrice() } }
        override fun onBillingServiceDisconnected() = Unit // the library reconnects when it's next needed
    })

    /** Asks Google Play what this account owns. Also notices a refund, or a slow payment that has gone through. */
    fun check() {
        if (!billing.isReady) return
        billing.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()) { result, purchases ->
            if (result.ok) onMain { own(purchases.filter { it.paid }) }
        }
    }

    private fun loadPrice() {
        val wanted = QueryProductDetailsParams.Product.newBuilder().setProductId(PRODUCT).setProductType(BillingClient.ProductType.INAPP).build()
        billing.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(listOf(wanted)).build()) { result, found ->
            if (result.ok) onMain { product = found.productDetailsList.firstOrNull(); price = product?.oneTimePurchaseOfferDetails?.formattedPrice }
        }
    }

    fun buy() {
        val p = product ?: return; val offer = p.oneTimePurchaseOfferDetails ?: return
        val item = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(p).apply { offer.offerToken?.let(::setOfferToken) }.build()
        val result = billing.launchBillingFlow(activity, BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(item)).build())
        if (!result.ok) bought(result, emptyList())
    }

    private fun bought(result: BillingResult, purchases: List<Purchase>) {
        when (result.responseCode) {
            BillingResponseCode.OK -> if (purchases.any { it.paid }) { own(purchases.filter { it.paid }); say("Ads removed. Thank you!") }
                else if (purchases.any { PRODUCT in it.products }) say("Your payment is being processed. Ads will go away once it's done.")
            BillingResponseCode.USER_CANCELED -> Unit
            BillingResponseCode.ITEM_ALREADY_OWNED -> check()
            else -> say("Google Play couldn't finish the purchase. Try again later.")
        }
    }

    private fun own(paid: List<Purchase>) {
        owned = paid.isNotEmpty(); prefs.edit { putBoolean(OWNED, owned) }
        // Google refunds a purchase that isn't confirmed within three days. A failure here is retried at the next check.
        paid.filter { !it.isAcknowledged }.forEach { billing.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(it.purchaseToken).build()) {} }
    }

    fun destroy() = billing.endConnection()

    private val BillingResult.ok get() = responseCode == BillingResponseCode.OK
    private val Purchase.paid get() = PRODUCT in products && purchaseState == Purchase.PurchaseState.PURCHASED
    private fun onMain(block: () -> Unit) = activity.runOnUiThread { if (!activity.isDestroyed) block() }

    private companion object { const val PRODUCT = "remove_ads"; const val OWNED = "adsRemoved" }
}
