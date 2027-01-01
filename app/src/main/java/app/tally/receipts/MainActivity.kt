package app.tally.receipts

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import app.tally.receipts.ads.Ads
import app.tally.receipts.ads.RemoveAds
import app.tally.receipts.ui.TallyApp
import app.tally.receipts.ui.TallyTheme
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult

class MainActivity : ComponentActivity() {
    private val vm by viewModels<TallyViewModel>()
    private lateinit var ads: Ads
    private lateinit var removeAds: RemoveAds

    private val pickFile = registerForActivityResult(OpenDocument()) { it?.let(vm::connectFile) }
    private val pickPhoto = registerForActivityResult(PickVisualMedia()) { it?.let(vm::scan) }
    private val consent = registerForActivityResult(StartIntentSenderForResult()) { vm.consentResult(it.resultCode == Activity.RESULT_OK, it.data) }
    private val scanner = registerForActivityResult(StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) GmsDocumentScanningResult.fromActivityResultIntent(r.data)?.pages?.firstOrNull()?.imageUri?.let(vm::scan)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) shared(intent)
        ads = Ads(this); removeAds = RemoveAds(this, vm::tell).also { it.start() }
        setContent {
            TallyTheme {
                LaunchedEffect(vm.ui.consent) {
                    vm.ui.consent?.let { consent.launch(IntentSenderRequest.Builder(it.intentSender).build()); vm.consentLaunched() }
                }
                LaunchedEffect(vm.ui.justSaved) { if (vm.ui.justSaved) { vm.savedSeen(); ads.receiptSaved() } }
                LaunchedEffect(removeAds.owned) { ads.update(removed = removeAds.owned) }
                TallyApp(vm, ads, removeAds, onScan = ::scan, onPhoto = ::photo, onPickFile = { pickFile.launch(SHEET_TYPES) })
            }
        }
    }

    override fun onResume() { super.onResume(); removeAds.check(); ViewCompat.requestApplyInsets(window.decorView) }

    override fun onDestroy() { ads.destroy(); removeAds.destroy(); super.onDestroy() }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); shared(intent) }

    private fun shared(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(vm::scanWhenReady)
    }

    private fun photo() = pickPhoto.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))

    /** Google's scanner finds the edges, straightens and cleans the page. Falls back to choosing a photo. */
    private fun scan() {
        val options = GmsDocumentScannerOptions.Builder().setGalleryImportAllowed(true).setPageLimit(1)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG).setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL).build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(this)
            .addOnSuccessListener { scanner.launch(IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener { photo() }
    }

    private companion object {
        val SHEET_TYPES = arrayOf("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "text/csv", "text/comma-separated-values", "application/vnd.google-apps.spreadsheet", "application/octet-stream")
    }
}
