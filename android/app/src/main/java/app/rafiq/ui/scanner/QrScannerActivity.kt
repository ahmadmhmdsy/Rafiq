package app.rafiq.ui.scanner

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.rafiq.R
import app.rafiq.RafiqApplication
import app.rafiq.data.RafiqLog
import app.rafiq.data.pairing.CameraFrameDecoder
import app.rafiq.ui.theme.RafiqTheme
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Camera QR scanner for pairing. Uses CameraX with [ImageAnalysis] (no ML Kit) and the pure
 * decoder in [CameraFrameDecoder]. The decoded link is returned through [QrScanResultBus];
 * cancelling, denying camera permission, or pressing back returns null.
 */
class QrScannerActivity : AppCompatActivity() {

    private var resultDelivered = false

    private val scannerLog: RafiqLog?
        get() = (application as? RafiqApplication)?.container?.rafiqLog

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scannerLog?.info(TAG, "qr_scanner_start")
        enableEdgeToEdge()
        setContent {
            RafiqTheme {
                QrScannerScreen(onResult = ::finishWithResult)
            }
        }
    }

    private fun finishWithResult(result: String?) {
        if (resultDelivered) return
        resultDelivered = true
        // Never log the decoded payload: a pairing QR contains the pairing code/token.
        scannerLog?.info(TAG, "qr_scanner_result delivered=" + (result != null))
        QrScanResultBus.deliver(result)
        if (!isFinishing) finish()
    }

    override fun onDestroy() {
        if (!resultDelivered && isFinishing) {
            resultDelivered = true
            scannerLog?.info(TAG, "qr_scanner_cancelled")
            QrScanResultBus.cancel()
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "QrScanner"
    }
}

private fun hasCameraPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED

@Composable
private fun QrScannerScreen(onResult: (String?) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasPermission by remember { mutableStateOf(hasCameraPermission(context)) }
    var cameraFailed by remember { mutableStateOf(false) }
    var requestedOnce by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
        requestedOnce = true
    }

    LaunchedEffect(Unit) {
        if (!hasPermission && !requestedOnce) {
            requestedOnce = true
            runCatching { permissionLauncher.launch(Manifest.permission.CAMERA) }
        }
    }

    // If the user allowed the camera in system settings, pick the grant up on return.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasPermission = hasCameraPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler { onResult(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("scanner_screen"),
    ) {
        if (hasPermission && !cameraFailed) {
            CameraPreview(
                modifier = Modifier.fillMaxSize(),
                onQrText = { text -> onResult(text) },
                onCameraError = { cameraFailed = true },
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(Color.Black.copy(alpha = 0.55f))
                .safeDrawingPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.scanner_title),
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
            )
            if (hasPermission && !cameraFailed) {
                Text(
                    text = stringResource(R.string.scanner_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.85f),
                    textAlign = TextAlign.Center,
                )
            }
        }

        if (!hasPermission) {
            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.scanner_permission_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.scanner_permission_body),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        TextButton(onClick = { onResult(null) }) {
                            Text(stringResource(R.string.scanner_cancel))
                        }
                        OutlinedButton(
                            onClick = {
                                openAppSettings(context)
                            },
                            modifier = Modifier.testTag("scanner_open_settings_button"),
                        ) {
                            Text(stringResource(R.string.scanner_open_settings))
                        }
                        Button(
                            onClick = {
                                runCatching {
                                    permissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            },
                            modifier = Modifier.testTag("scanner_grant_button"),
                        ) {
                            Text(stringResource(R.string.scanner_grant))
                        }
                    }
                }
            }
        } else if (cameraFailed) {
            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.scanner_camera_error),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        Button(onClick = { onResult(null) }) {
                            Text(stringResource(R.string.scanner_cancel))
                        }
                    }
                }
            }
        } else {
            // Visual scan guide (corner brackets) so the user knows where to aim.
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(48.dp)
                    .fillMaxWidth()
                    .height(220.dp),
            )
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .safeDrawingPadding()
                    .padding(bottom = 24.dp),
            ) {
                OutlinedButton(
                    onClick = { onResult(null) },
                    modifier = Modifier.testTag("scanner_cancel_button"),
                ) {
                    Text(stringResource(R.string.scanner_cancel), color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun CameraPreview(
    modifier: Modifier = Modifier,
    onQrText: (String) -> Unit,
    onCameraError: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    val delivered = remember { AtomicBoolean(false) }
    val log = remember {
        (context.applicationContext as? RafiqApplication)?.container?.rafiqLog ?: RafiqLog()
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier,
    )

    DisposableEffect(lifecycleOwner) {
        val analysisExecutor = Executors.newSingleThreadExecutor()
        val mainExecutor = ContextCompat.getMainExecutor(context)
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var boundProvider: ProcessCameraProvider? = null
        log.info("QrScanner", "camera_preview_start")
        lateinit var binding: CameraPreviewBinding<ProcessCameraProvider>
        binding = CameraPreviewBinding(
            providerFuture = providerFuture,
            mainExecutor = mainExecutor,
            log = log,
            tag = "QrScanner",
            onBind = bind@{ provider ->
                boundProvider = provider
                if (binding.isDisposed() || analysisExecutor.isShutdown) {
                    log.info("QrScanner", "camera_bind_after_dispose_skipped")
                    return@bind
                }
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                if (analysisExecutor.isShutdown || binding.isDisposed()) {
                    log.info("QrScanner", "camera_bind_after_dispose_skipped")
                    return@bind
                }
                // Only hand the analyzer to CameraX while the executor can still accept it.
                analysis.setAnalyzer(analysisExecutor) { image ->
                    try {
                        if (analysisExecutor.isShutdown || binding.isDisposed()) return@setAnalyzer
                        val text = CameraFrameDecoder.decode(image)
                        if (!text.isNullOrBlank() && delivered.compareAndSet(false, true)) {
                            mainExecutor.execute { onQrText(text) }
                        }
                    } catch (_: Throwable) {
                        // A single malformed frame must never stop the scanner.
                    } finally {
                        image.close()
                    }
                }
                if (binding.isDisposed() || analysisExecutor.isShutdown) {
                    log.info("QrScanner", "camera_bind_after_dispose_skipped")
                    return@bind
                }
                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis,
                )
                log.info("QrScanner", "camera_bind_ok")
            },
            onError = { onCameraError() },
        )
        binding.start()
        onDispose {
            binding.dispose {
                try {
                    boundProvider?.unbindAll()
                } catch (_: Throwable) {
                    // Provider already released.
                }
            }
            analysisExecutor.shutdown()
        }
    }
}

private fun openAppSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
