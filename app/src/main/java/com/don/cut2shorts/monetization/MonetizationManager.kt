package com.don.cut2shorts.monetization

import android.app.Activity
import android.content.Context
import android.widget.Toast
import com.android.billingclient.api.*
import com.don.cut2shorts.BuildConfig
import com.google.android.gms.ads.*
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class MonetizationManager(private val context: Context) : PurchasesUpdatedListener {

    companion object {
        const val PRODUCT_LIFETIME_PRO = "cut2shorts_pro_lifetime"
        const val PRODUCT_ANNUAL_PRO = "cut2shorts_pro_annual"

        const val BANNER_AD_UNIT = "ca-app-pub-3940256099942544/6300978111"
        const val INTERSTITIAL_AD_UNIT = "ca-app-pub-3940256099942544/1033173712"
        const val REWARDED_AD_UNIT = "ca-app-pub-3940256099942544/5224354917"
        private const val INTERSTITIAL_COOLDOWN_MS = 180_000L
    }

    private val _isProUser = MutableStateFlow(BuildConfig.DEBUG)
    val isProUser: StateFlow<Boolean> = _isProUser

    private var interstitialAd: InterstitialAd? = null
    private var rewardedAd: RewardedAd? = null
    private var lastInterstitialShownMs = 0L

    private val billingClient: BillingClient = BillingClient.newBuilder(context)
        .setListener(this)
        .enablePendingPurchases()
        .build()

    fun initialize() {
        MobileAds.initialize(context)
        loadInterstitial()
        loadRewarded()
        connectBilling()
    }

    private fun connectBilling() {
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    restorePurchases()
                }
            }
            override fun onBillingServiceDisconnected() {}
        })
    }

    fun restorePurchases() {
        if (BuildConfig.DEBUG) {
            _isProUser.value = true
            return
        }
        val inAppParams = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP).build()
        billingClient.queryPurchasesAsync(inAppParams) { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK &&
                purchases.any { it.products.contains(PRODUCT_LIFETIME_PRO) }
            ) {
                _isProUser.value = true
            }
        }
    }

    fun toggleDebugPro() {
        if (!BuildConfig.DEBUG) return
        _isProUser.value = !_isProUser.value
    }

    private fun loadInterstitial() {
        InterstitialAd.load(
            context, INTERSTITIAL_AD_UNIT, AdRequest.Builder().build(),
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) { interstitialAd = ad }
                override fun onAdFailedToLoad(error: LoadAdError) { interstitialAd = null }
            }
        )
    }

    fun showInterstitialIfEligible(activity: Activity) {
        if (_isProUser.value) return
        val now = System.currentTimeMillis()
        if (now - lastInterstitialShownMs < INTERSTITIAL_COOLDOWN_MS) return
        interstitialAd?.let {
            it.show(activity)
            lastInterstitialShownMs = now
            interstitialAd = null
            loadInterstitial()
        }
    }

    private fun loadRewarded() {
        RewardedAd.load(
            context, REWARDED_AD_UNIT, AdRequest.Builder().build(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: RewardedAd) { rewardedAd = ad }
                override fun onAdFailedToLoad(error: LoadAdError) { rewardedAd = null }
            }
        )
    }

    fun showRewardedForExport(activity: Activity, onRewarded: () -> Unit) {
        if (_isProUser.value) {
            onRewarded()
            return
        }
        val ad = rewardedAd
        if (ad == null) {
            Toast.makeText(context, "광고를 불러오는 중입니다. 잠시 후 다시 시도해 주세요.", Toast.LENGTH_SHORT).show()
            loadRewarded()
            return
        }
        ad.show(activity) { onRewarded() }
        rewardedAd = null
        loadRewarded()
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        if (result.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
            _isProUser.value = true
        }
    }
}
