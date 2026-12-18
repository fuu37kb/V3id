package com.layarid.gametranslator

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.layarid.gametranslator.service.FloatingTranslatorService
import com.layarid.gametranslator.translator.SmartGameTranslator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_REGRANT_PROJECTION = "regrant_projection"
    }

    private lateinit var modelStatusText: TextView
    private lateinit var statusText: TextView
    private lateinit var downloadModelButton: Button
    private lateinit var toggleButton: Button
    private lateinit var smartTranslator: SmartGameTranslator

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        launchScreenCapturePrompt()
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            checkNotificationAndLaunchProjection()
        } else {
            statusText.text = "Izin 'Tampilkan di atas aplikasi lain' diperlukan untuk tombol melayang."
        }
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, FloatingTranslatorService::class.java).apply {
                putExtra(FloatingTranslatorService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(FloatingTranslatorService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            statusText.text = "Tombol melayang aktif! Buka game kamu (misal Graveyard Keeper) lalu ketuk tombolnya."
        } else {
            statusText.text = "Izin tangkap layar dibatalkan."
            Toast.makeText(this, "Izin tangkap layar diperlukan agar LayarID bisa membaca teks.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        modelStatusText = findViewById(R.id.tvModelStatus)
        statusText = findViewById(R.id.tvStatus)
        downloadModelButton = findViewById(R.id.btnDownloadModel)
        toggleButton = findViewById(R.id.btnStartFloating)
        smartTranslator = SmartGameTranslator(applicationContext)

        refreshAndDownloadModel(autoTriggered = true)

        downloadModelButton.setOnClickListener {
            refreshAndDownloadModel(autoTriggered = false)
        }

        toggleButton.setOnClickListener {
            startFloatingFlow()
        }

        handleRegrantIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleRegrantIntent(intent)
    }

    private fun handleRegrantIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_REGRANT_PROJECTION, false) == true) {
            intent.removeExtra(EXTRA_REGRANT_PROJECTION)
            startFloatingFlow()
        }
    }

    private fun refreshAndDownloadModel(autoTriggered: Boolean) {
        downloadModelButton.isEnabled = false
        modelStatusText.text = "Memeriksa status kamus offline Inggris -> Indonesia..."

        lifecycleScope.launch {
            val alreadyDownloaded = withContext(Dispatchers.IO) {
                smartTranslator.isIndonesianModelDownloaded()
            }

            if (alreadyDownloaded) {
                modelStatusText.text = "Kamus Offline EN -> ID: Terpasang & Siap (100% Offline)"
                statusText.text = "Kamus Graveyard Keeper (120+ istilah) & model EN-ID siap digunakan."
                downloadModelButton.text = "Kamus Offline Sudah Siap"
                downloadModelButton.isEnabled = true
                return@launch
            }

            modelStatusText.text = "Mengunduh model offline Inggris -> Indonesia (~28 MB, Wi-Fi/Seluler)..."
            statusText.text = if (autoTriggered) {
                "Menyiapkan model terjemahan pertama kali..."
            } else {
                "Sedang mengunduh model offline ML Kit..."
            }

            runCatching {
                withContext(Dispatchers.IO) {
                    smartTranslator.ensureOfflineModelReady()
                }
            }.onSuccess {
                modelStatusText.text = "Kamus Offline EN -> ID: Terpasang & Siap (100% Offline)"
                statusText.text = "Berhasil! Sekarang matikan internet pun tetap bisa menerjemahkan."
                downloadModelButton.text = "Kamus Offline Sudah Siap"
                downloadModelButton.isEnabled = true
                Toast.makeText(this@MainActivity, "Kamus offline EN-ID siap dipakai!", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                modelStatusText.text = "Kamus Offline EN -> ID: Belum terunduh"
                statusText.text = "Unduhan gagal (${err.localizedMessage ?: "cek koneksi"}). Kamu tetap bisa memakai kamus istilah game atau coba unduh lagi."
                downloadModelButton.text = "Unduh Kamus Offline EN -> ID"
                downloadModelButton.isEnabled = true
            }
        }
    }

    private fun startFloatingFlow() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Aktifkan izin tampil di atas aplikasi lain untuk LayarID.", Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
            return
        }
        checkNotificationAndLaunchProjection()
    }

    private fun checkNotificationAndLaunchProjection() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        launchScreenCapturePrompt()
    }

    private fun launchScreenCapturePrompt() {
        Toast.makeText(
            this,
            "Jika muncul pilihan di Android 14/15/16, pilih 'Seluruh layar' (Entire screen).",
            Toast.LENGTH_LONG
        ).show()
        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    override fun onDestroy() {
        smartTranslator.close()
        super.onDestroy()
    }
}
