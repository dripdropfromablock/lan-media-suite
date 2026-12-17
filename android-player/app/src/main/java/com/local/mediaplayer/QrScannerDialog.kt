package com.local.mediaplayer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

@SuppressLint("MissingPermission")
@Composable
fun QrScannerOverlay(
    onScanned: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var camError by remember { mutableStateOf<String?>(null) }
    var texRef by remember { mutableStateOf<TextureView?>(null) }
    var sessionStarter by remember { mutableStateOf<(() -> Unit)?>(null) }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val reader = remember {
        MultiFormatReader().apply {
            setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
        }
    }

    DisposableEffect(Unit) {
        val bgThread = HandlerThread("qr-camera").apply { start() }
        val bgHandler = Handler(bgThread.looper)
        val camMgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val camId = camMgr.cameraIdList.firstOrNull { id ->
            camMgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
        } ?: camMgr.cameraIdList.firstOrNull()

        var cameraDevice: CameraDevice? = null
        var captureSession: CameraCaptureSession? = null
        var previewSurface: Surface? = null
        var imageReader: ImageReader? = null
        var lastScanAt = 0L
        var found = false

        fun tryOpenSession() {
            val dev = cameraDevice ?: return
            val tex = texRef ?: return
            val st = tex.surfaceTexture ?: return
            if (captureSession != null) return
            st.setDefaultBufferSize(640, 480)
            val surf = Surface(st).also { previewSurface = it }
            val ir = imageReader ?: return
            runCatching {
                val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(surf)
                    addTarget(ir.surface)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                }
                @Suppress("DEPRECATION")
                dev.createCaptureSession(
                    listOf(surf, ir.surface),
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            captureSession = session
                            runCatching { session.setRepeatingRequest(req.build(), null, bgHandler) }
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            mainHandler.post { camError = "Could not start camera preview." }
                        }
                    },
                    bgHandler,
                )
            }.onFailure {
                mainHandler.post { camError = it.message ?: "Camera error." }
            }
        }
        sessionStarter = ::tryOpenSession
        if (texRef?.surfaceTexture != null) tryOpenSession()

        if (camId == null) {
            camError = "No camera found on this device."
        } else {
            val ir = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2).also { imageReader = it }
            ir.setOnImageAvailableListener({ imgReader ->
                val img = imgReader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now = SystemClock.elapsedRealtime()
                    if (found || now - lastScanAt < 180L) return@setOnImageAvailableListener
                    lastScanAt = now
                    val w = img.width
                    val h = img.height
                    val plane = img.planes[0]
                    val buf = plane.buffer
                    val rowStride = plane.rowStride
                    val yBytes = ByteArray(w * h)
                    if (rowStride == w) {
                        buf.get(yBytes)
                    } else {
                        for (row in 0 until h) {
                            buf.position(row * rowStride)
                            buf.get(yBytes, row * w, w)
                        }
                    }
                    val src = PlanarYUVLuminanceSource(yBytes, w, h, 0, 0, w, h, false)
                    val bitmap = BinaryBitmap(HybridBinarizer(src))
                    val text = try {
                        reader.decodeWithState(bitmap).text
                    } catch (_: NotFoundException) {
                        null
                    } finally {
                        reader.reset()
                    }
                    if (!text.isNullOrBlank()) {
                        found = true
                        mainHandler.post { onScanned(text) }
                    }
                } catch (_: Exception) {
                } finally {
                    img.close()
                }
            }, bgHandler)

            runCatching {
                camMgr.openCamera(
                    camId,
                    object : CameraDevice.StateCallback() {
                        override fun onOpened(camera: CameraDevice) {
                            cameraDevice = camera
                            tryOpenSession()
                        }

                        override fun onDisconnected(camera: CameraDevice) {
                            camera.close()
                        }

                        override fun onError(camera: CameraDevice, error: Int) {
                            camera.close()
                            mainHandler.post { camError = "Camera error ($error)." }
                        }
                    },
                    bgHandler,
                )
            }.onFailure {
                camError = it.message ?: "Could not open camera."
            }
        }

        onDispose {
            runCatching { captureSession?.close() }
            runCatching { cameraDevice?.close() }
            runCatching { previewSurface?.release() }
            runCatching { imageReader?.close() }
            bgThread.quitSafely()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.85f))
            .padding(20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Palette.Surface)
                .border(1.dp, Palette.Border, RoundedCornerShape(16.dp))
                .padding(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Scan PC QR Code", color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                IconButton(onClick = onDismiss) {
                    Icon(AppIcons.Close, contentDescription = "Close", tint = Palette.Muted)
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                if (camError != null) {
                    Text(camError!!, color = Color(0xFFFCA5A5), fontSize = 13.sp, modifier = Modifier.padding(16.dp))
                } else {
                    AndroidView(
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                texRef = this
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                        sessionStarter?.invoke()
                                    }
                                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(
                        modifier = Modifier
                            .size(190.dp)
                            .border(2.dp, Palette.Accent, RoundedCornerShape(14.dp)),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Click QR on Media Downloader (PC) and point the camera at the square.",
                color = Palette.Muted,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
        }
    }
}
