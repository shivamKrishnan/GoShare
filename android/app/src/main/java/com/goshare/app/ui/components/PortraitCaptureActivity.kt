package com.goshare.app.ui.components

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.Toast
import com.goshare.app.R
import com.goshare.app.utils.QrCodeImageDecoder
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView

/**
 * Custom CaptureActivity locked to portrait orientation for camera QR scanning,
 * featuring torch toggle, close button, and "Scan Photo / Screenshot" from device gallery.
 */
class PortraitCaptureActivity : CaptureActivity() {

    private var barcodeScannerView: DecoratedBarcodeView? = null
    private var isTorchOn = false

    companion object {
        private const val REQUEST_PICK_IMAGE = 0x5CA9
    }

    override fun initializeContent(): DecoratedBarcodeView {
        setContentView(R.layout.activity_portrait_capture)
        val view: DecoratedBarcodeView = findViewById(R.id.zxing_barcode_scanner)
        barcodeScannerView = view
        return view
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Close / Back button
        findViewById<View>(R.id.btn_back)?.setOnClickListener {
            finish()
        }

        // Torch toggle button
        val btnTorch = findViewById<ImageButton>(R.id.btn_torch)
        btnTorch?.setOnClickListener {
            toggleTorch(btnTorch)
        }

        // Pick photo / screenshot from gallery
        findViewById<View>(R.id.btn_pick_image)?.setOnClickListener {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            startActivityForResult(
                Intent.createChooser(intent, "Select QR Code Screenshot or Photo"),
                REQUEST_PICK_IMAGE
            )
        }
    }

    private fun toggleTorch(btn: ImageButton) {
        barcodeScannerView?.let { bv ->
            if (isTorchOn) {
                bv.setTorchOff()
                isTorchOn = false
                btn.setImageResource(R.drawable.ic_flash_off)
            } else {
                bv.setTorchOn()
                isTorchOn = true
                btn.setImageResource(R.drawable.ic_flash_on)
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_PICK_IMAGE && resultCode == Activity.RESULT_OK) {
            val uri: Uri? = data?.data
            if (uri != null) {
                handlePickedImageUri(uri)
            }
        }
    }

    private fun handlePickedImageUri(uri: Uri) {
        try {
            val decodedText = QrCodeImageDecoder.decodeQrFromUri(this, uri)
            if (!decodedText.isNullOrEmpty()) {
                val resultIntent = Intent().apply {
                    putExtra("SCAN_RESULT", decodedText)
                    putExtra("SCAN_RESULT_FORMAT", "QR_CODE")
                }
                setResult(Activity.RESULT_OK, resultIntent)
                finish()
            } else {
                Toast.makeText(
                    this,
                    "No QR code found in the selected photo or screenshot",
                    Toast.LENGTH_LONG
                ).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Error reading image: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
