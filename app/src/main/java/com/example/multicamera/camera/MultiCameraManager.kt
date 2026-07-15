package com.example.multicamera.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 多摄像头同时拍照管理器
 *
 * 基于 Camera2 API 实现。Android 11 (API 30) 起官方支持 camera.concurrent
 * (可同时打开逻辑摄像头背后对应的多个物理摄像头，例如前置+后置主摄+广角+长焦)。
 *
 * 本管理器：
 *  - 枚举所有可用摄像头(含 logical 多摄)
 *  - 同时为每个目标摄像头打开 CameraDevice
 *  - 每个 camera 配一个 ImageReader 接收 JPEG
 *  - 触发同步拍照，全部回调后通过 [MultiCaptureResult] 返回
 */
class MultiCameraManager(private val context: Context) {

    companion object {
        private const val TAG = "MultiCameraMgr"
        private const val MAX_CAMERAS = 4
    }

    private val cameraManager: CameraManager =
        context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private val openedCameras = mutableMapOf<String, CameraDevice>()
    private val imageReaders = mutableMapOf<String, ImageReader>()

    /** 后台线程 */
    fun startBackgroundThread() {
        if (backgroundThread != null) return
        val thread = HandlerThread("CameraBackground").apply { start() }
        backgroundThread = thread
        backgroundHandler = Handler(thread.looper)
    }

    fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join()
        } catch (e: InterruptedException) {
            Log.e(TAG, "stop bg thread", e)
        }
        backgroundThread = null
        backgroundHandler = null
    }

    /**
     * 获取所有可用的摄像头 ID 列表，附带其面向方向。
     */
    @SuppressLint("UnsafeOptInUsageError")
    fun enumerateCameras(): List<CameraInfo> {
        val list = mutableListOf<CameraInfo>()
        try {
            for (id in cameraManager.cameraIdList) {
                val chars = cameraManager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                val isLogical = chars.physicalCameraIds.size > 1
                val facingLabel = when (facing) {
                    CameraCharacteristics.LENS_FACING_BACK -> "后置"
                    CameraCharacteristics.LENS_FACING_FRONT -> "前置"
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "外置"
                    else -> "未知"
                }
                // 物理摄像头（在 logical 下展开）
                val physicalIds = chars.physicalCameraIds
                list.add(
                    CameraInfo(
                        cameraId = id,
                        facing = facingLabel,
                        facingFlag = facing ?: -1,
                        isLogical = isLogical,
                        physicalIds = physicalIds.toList()
                    )
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "enumerateCameras", e)
        }
        return list
    }

    /**
     * 同时打开多个摄像头并拍照。
     *
     * @param cameraIds 需要同时使用的摄像头 ID 列表（最多 [MAX_CAMERAS] 个）
     * @param photoSize 每张照片期望尺寸（设备不支持时取最接近的）
     */
    suspend fun captureSimultaneously(
        cameraIds: List<String>,
        photoSize: Size = Size(1920, 1080)
    ): List<MultiCaptureResult> {
        require(cameraIds.isNotEmpty()) { "未选择任何摄像头" }
        require(cameraIds.size <= MAX_CAMERAS) { "最多支持 $MAX_CAMERAS 个摄像头同时拍照" }

        startBackgroundThread()
        val handler = backgroundHandler ?: throw IllegalStateException("background handler 未启动")

        // 1. 打开所有摄像头
        val devices = openAllCameras(cameraIds, handler)

        // 2. 并发触发拍照
        val pending = AtomicInteger(devices.size)
        val results = mutableListOf<MultiCaptureResult>()

        return suspendCancellableCoroutine { cont ->
            val lock = Any()

            devices.forEach { (cameraId, device) ->
                val reader = createImageReader(cameraId, photoSize)
                imageReaders[cameraId] = reader

                reader.setOnImageAvailableListener({ r ->
                    val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                    val bytes = imageToBytes(image)
                    image.close()
                    val result = MultiCaptureResult(
                        cameraId = cameraId,
                        jpegBytes = bytes,
                        width = photoSize.width,
                        height = photoSize.height
                    )
                    synchronized(lock) { results.add(result) }
                    if (pending.decrementAndGet() == 0) {
                        cont.resume(results.toList())
                    }
                }, handler)

                try {
                    val surfaces = listOf<Surface>(reader.surface)
                    device.createCaptureSession(
                        surfaces,
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                val req = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                                req.addTarget(reader.surface)
                                req.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_USE_SCENE_MODE)
                                req.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                req.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                req.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
                                // 方向由后续 Exif 处理统一处理
                                try {
                                    session.capture(req.build(), object : CameraCaptureSession.CaptureCallback() {
                                        // 等待 ImageReader 回调即可
                                    }, handler)
                                } catch (e: Exception) {
                                    Log.e(TAG, "capture failed: $cameraId", e)
                                    synchronized(lock) { results.add(MultiCaptureResult(cameraId, ByteArray(0), 0, 0, e.message)) }
                                    if (pending.decrementAndGet() == 0) cont.resume(results.toList())
                                }
                            }

                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                synchronized(lock) {
                                    results.add(MultiCaptureResult(cameraId, ByteArray(0), 0, 0, "session 配置失败"))
                                }
                                if (pending.decrementAndGet() == 0) cont.resume(results.toList())
                            }
                        },
                        handler
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "createCaptureSession failed: $cameraId", e)
                    synchronized(lock) {
                        results.add(MultiCaptureResult(cameraId, ByteArray(0), 0, 0, e.message))
                    }
                    if (pending.decrementAndGet() == 0) cont.resume(results.toList())
                }
            }

            cont.invokeOnCancellation { releaseAll() }
        }
    }

    private suspend fun openAllCameras(
        cameraIds: List<String>,
        handler: Handler
    ): Map<String, CameraDevice> {
        val result = mutableMapOf<String, CameraDevice>()
        for (id in cameraIds) {
            val device = openCamera(id, handler)
            result[id] = device
        }
        return result
    }

    private suspend fun openCamera(cameraId: String, handler: Handler): CameraDevice =
        suspendCancellableCoroutine { cont ->
            try {
                cameraManager.openCamera(
                    cameraId,
                    object : CameraDevice.StateCallback() {
                        override fun onOpened(device: CameraDevice) {
                            openedCameras[cameraId] = device
                            cont.resume(device)
                        }

                        override fun onDisconnected(device: CameraDevice) {
                            device.close()
                            openedCameras.remove(cameraId)
                        }

                        override fun onError(device: CameraDevice, error: Int) {
                            device.close()
                            openedCameras.remove(cameraId)
                            val msg = "打开摄像头 $cameraId 失败: code=$error"
                            if (cont.isActive) cont.resumeWithException(CameraOpenException(msg))
                        }
                    },
                    handler
                )
            } catch (e: SecurityException) {
                cont.resumeWithException(CameraOpenException("缺少相机权限"))
            } catch (e: Exception) {
                cont.resumeWithException(CameraOpenException("打开摄像头失败: ${e.message}"))
            }
        }

    @SuppressLint("UnsafeOptInUsageError")
    private fun createImageReader(cameraId: String, size: Size): ImageReader {
        val actual = chooseOptimalSize(cameraId, size)
        return ImageReader.newInstance(
            actual.width, actual.height, ImageFormat.JPEG, /*maxImages*/ 2
        )
    }

    private fun chooseOptimalSize(cameraId: String, target: Size): Size {
        return try {
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(ImageFormat.JPEG) ?: return target
            sizes.minByOrNull {
                Math.abs(it.width - target.width) + Math.abs(it.height - target.height)
            } ?: target
        } catch (e: Exception) {
            target
        }
    }

    private fun imageToBytes(image: Image): ByteArray {
        val buffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        return bytes
    }

    fun releaseAll() {
        openedCameras.values.forEach { runCatching { it.close() } }
        openedCameras.clear()
        imageReaders.values.forEach { runCatching { it.close() } }
        imageReaders.clear()
    }

    data class CameraInfo(
        val cameraId: String,
        val facing: String,
        val facingFlag: Int,
        val isLogical: Boolean,
        val physicalIds: List<String>
    )

    data class MultiCaptureResult(
        val cameraId: String,
        val jpegBytes: ByteArray,
        val width: Int,
        val height: Int,
        val error: String? = null
    ) {
        val success: Boolean get() = error == null && jpegBytes.isNotEmpty()
    }

    class CameraOpenException(message: String) : RuntimeException(message)
}
