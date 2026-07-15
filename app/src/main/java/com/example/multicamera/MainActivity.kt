package com.example.multicamera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.example.multicamera.camera.LocationHelper
import com.example.multicamera.camera.MultiCameraManager
import com.example.multicamera.databinding.ActivityMainBinding
import com.example.multicamera.image.ImageComposer
import com.example.multicamera.image.ImageStorage
import com.example.multicamera.image.WatermarkRenderer
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraManager: MultiCameraManager
    private lateinit var locationHelper: LocationHelper

    private val cameras = mutableListOf<MultiCameraManager.CameraInfo>()
    private var composedBitmap: Bitmap? = null
    private var savedUri: Uri? = null

    private val requiredPermissions = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    )

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val cameraGranted = result[Manifest.permission.CAMERA] == true
        if (!cameraGranted) {
            toast(getString(R.string.msg_perm_required))
            return@registerForActivityResult
        }
        initCameras()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraManager = MultiCameraManager(this)
        locationHelper = LocationHelper(this)

        // 检查权限
        val cameraGranted = checkSelfPermission(Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        if (!cameraGranted) {
            permissionLauncher.launch(requiredPermissions)
        } else {
            initCameras()
        }

        binding.btnCapture.setOnClickListener { onCapture() }
        binding.btnSave.setOnClickListener { onSave() }
        binding.btnShare.setOnClickListener { onShare() }
    }

    private fun initCameras() {
        lifecycleScope.launch(Dispatchers.IO) {
            val list = cameraManager.enumerateCameras()
            withContext(Dispatchers.Main) {
                cameras.clear()
                cameras.addAll(list)
                populateCameraChips()
            }
        }
    }

    private fun populateCameraChips() {
        val group: ChipGroup = binding.chipGroupCameras
        group.removeAllViews()
        if (cameras.isEmpty()) {
            binding.tvCameraInfo.text = getString(R.string.msg_no_camera)
            return
        }

        val facingName = { f: Int ->
            when (f) {
                0 -> getString(R.string.lbl_back)  // LENS_FACING_BACK = 0
                1 -> getString(R.string.lbl_front) // LENS_FACING_FRONT = 1
                2 -> getString(R.string.lbl_external)
                else -> getString(R.string.lbl_unknown)
            }
        }

        val sb = StringBuilder()
        sb.append("发现 ${cameras.size} 个摄像头：\n")
        cameras.forEachIndexed { index, c ->
            sb.append("• #${c.cameraId} ${facingName(c.facingFlag)}")
            if (c.isLogical) sb.append(" ${getString(R.string.lbl_logical)}")
            sb.append("\n")

            val chip = Chip(this).apply {
                text = "${facingName(c.facingFlag)} #${c.cameraId}"
                isCheckable = true
                isChecked = index < 4 // 默认选前 4 个
                isClickable = true
            }
            group.addView(chip)
        }
        binding.tvCameraInfo.text = sb.toString()
    }

    private fun selectedCameraIds(): List<MultiCameraManager.CameraInfo> {
        val ids = mutableListOf<MultiCameraManager.CameraInfo>()
        for (i in 0 until binding.chipGroupCameras.childCount) {
            val chip = binding.chipGroupCameras.getChildAt(i) as? Chip ?: continue
            if (chip.isChecked) {
                val cam = cameras.getOrNull(i) ?: continue
                ids.add(cam)
            }
        }
        return ids
    }

    private data class CaptureInput(
        val selected: List<MultiCameraManager.CameraInfo>,
        val watermark: WatermarkRenderer.WatermarkConfig,
        val labelsByCamera: Map<String, String>
    )

    private fun onCapture() {
        val selected = selectedCameraIds()
        if (selected.isEmpty()) {
            toast("请至少选择一个摄像头")
            return
        }
        if (selected.size == 1) {
            toast("建议至少选择 2 个摄像头以体现“前后视”合成效果")
        }

        // 在主线程一次性读取所有 UI 输入，避免在后台线程访问 View
        val wantLocation = binding.swLocation.isChecked
        val showLabel = binding.swLabel.isChecked
        val showGrid = binding.swGrid.isChecked
        val titleText = binding.etCustomText.text.toString().ifBlank { getString(R.string.default_title_text) }
        val logoText = binding.etLogoText.text.toString().ifBlank { getString(R.string.default_logo_text) }
        val labelsByCamera = selected.associate { cam ->
            cam.cameraId to if (showLabel) facingName(cam.facingFlag) else ""
        }
        val input = CaptureInput(
            selected = selected,
            labelsByCamera = labelsByCamera,
            watermark = WatermarkRenderer.WatermarkConfig(
                title = titleText,
                timestamp = java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()
                ).format(java.util.Date()),
                location = null,
                latitude = null,
                longitude = null,
                logoText = logoText,
                showGrid = showGrid
            )
        )

        composedBitmap = null
        savedUri = null
        binding.btnSave.isEnabled = false
        binding.btnShare.isEnabled = false
        binding.ivPreview.setImageDrawable(null)
        binding.tvStatus.text = getString(R.string.msg_capturing)
        binding.btnCapture.isEnabled = false

        lifecycleScope.launch {
            val location = if (wantLocation) {
                withContext(Dispatchers.IO) { locationHelper.getLastLocation() }
            } else null
            val watermark = input.watermark.copy(
                location = location?.address,
                latitude = location?.latitude,
                longitude = location?.longitude
            )

            val results = withContext(Dispatchers.IO) {
                runCatching {
                    cameraManager.captureSimultaneously(
                        cameraIds = input.selected.map { it.cameraId }
                    )
                }
            }

            binding.tvStatus.text = getString(R.string.msg_composing)

            val composed = withContext(Dispatchers.Default) {
                val capt = results.getOrNull()
                if (capt == null) {
                    Result.failure<Bitmap>(
                        results.exceptionOrNull() ?: IllegalStateException("拍照失败")
                    )
                } else {
                    composeImages(input.selected, capt, watermark, input.labelsByCamera)
                }
            }

            binding.btnCapture.isEnabled = true
            composed.onSuccess { bmp ->
                composedBitmap = bmp
                binding.ivPreview.setImageBitmap(bmp)
                binding.btnSave.isEnabled = true
                binding.btnShare.isEnabled = true
                binding.tvStatus.text = "合成完成，点击「保存到相册」即可保存"
            }.onFailure { e ->
                binding.tvStatus.text = "失败：${e.message}"
                toast("失败：${e.message}")
            }
        }
    }

    private fun facingName(f: Int): String = when (f) {
        0 -> getString(R.string.lbl_back)
        1 -> getString(R.string.lbl_front)
        2 -> getString(R.string.lbl_external)
        else -> getString(R.string.lbl_unknown)
    }

    private fun composeImages(
        selected: List<MultiCameraManager.CameraInfo>,
        results: List<MultiCameraManager.MultiCaptureResult>,
        watermark: WatermarkRenderer.WatermarkConfig,
        labelsByCamera: Map<String, String>
    ): Result<Bitmap> = runCatching {
        val labeled = selected.mapNotNull { cam ->
            val r = results.firstOrNull { it.cameraId == cam.cameraId && it.success }
                ?: return@mapNotNull null
            ImageComposer.LabeledImage(
                label = labelsByCamera[cam.cameraId] ?: "",
                jpegBytes = r.jpegBytes,
                facing = cam.facingFlag
            )
        }
        require(labeled.isNotEmpty()) {
            val errs = results.filter { !it.success }.joinToString { it.error ?: "未知" }
            getString(R.string.msg_capture_failed, errs)
        }
        ImageComposer.compose(labeled, watermark)
    }

    private fun onSave() {
        val bmp = composedBitmap ?: return
        binding.btnSave.isEnabled = false
        binding.tvStatus.text = "保存中…"

        lifecycleScope.launch(Dispatchers.IO) {
            val uri = ImageStorage.save(this@MainActivity, bmp)
            withContext(Dispatchers.Main) {
                binding.btnSave.isEnabled = true
                if (uri != null) {
                    savedUri = uri
                    binding.tvStatus.text = getString(R.string.msg_saved, uri.toString())
                    toast("已保存到相册")
                } else {
                    binding.tvStatus.text = getString(R.string.msg_save_failed, "未知错误")
                    toast("保存失败")
                }
            }
        }
    }

    private fun onShare() {
        val bmp = composedBitmap ?: return
        // 临时写入 cache 并通过 FileProvider 分享
        lifecycleScope.launch(Dispatchers.IO) {
            val file = File(cacheDir, "share_mc.jpg")
            FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            val uri = FileProvider.getUriForFile(
                this@MainActivity, "${packageName}.fileprovider", file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            withContext(Dispatchers.Main) {
                startActivity(Intent.createChooser(intent, "分享合成图"))
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { cameraManager.releaseAll() }
        runCatching { cameraManager.stopBackgroundThread() }
    }
}
