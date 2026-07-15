# 多摄合成 (MultiCameraShot)

一个 Android App，可**同时调用多个摄像头**（前视 + 后视 + 广角/长焦等多摄）拍照，将多张照片**自动合成**为一张图，并叠加**水印**（标题、时间、位置/经纬度、Logo、三分构图线）。

## 功能

- 基于 Camera2 API 同时打开并触发多个摄像头拍照（需 Android 11 / API 30+，且设备支持 `camera.concurrent`）。
- 自动枚举所有摄像头（含 logical 多摄组合），用 Chip 多选。
- 自适应网格布局拼接多张照片，统一处理 EXIF 旋转。
- 水印：半透明渐变底栏 + 标题/时间戳/位置/经纬度 + 右上角圆形 Logo + 构图三分线 + 镜头标签（前视/后视）。
- 一键保存到相册 `Pictures/MultiCameraShot`，支持分享。

## 目录结构

```
app/src/main/java/com/example/multicamera/
├── MainActivity.kt                 # 主界面与流程编排
├── camera/
│   ├── MultiCameraManager.kt       # 多摄像头同时拍照 (Camera2)
│   └── LocationHelper.kt           # 定位与反查地址 (水印用)
└── image/
    ├── ImageComposer.kt            # 多图网格合成 + EXIF
    ├── WatermarkRenderer.kt        # 水印绘制
    └── ImageStorage.kt             # 保存到相册 (MediaStore)
```

## 构建

需要 Android Studio（带 Android SDK，compileSdk 34，minSdk 30）。

```bash
# 生成 gradle wrapper jar（若仓库未附带），或直接用 Android Studio 打开
gradle wrapper --gradle-version 8.5
./gradlew :app:assembleDebug
```

或在 Android Studio 中直接 Open 本目录，等待 Gradle Sync 后 Run。

## 权限

- `CAMERA`：拍照（运行时申请）。
- `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`：水印中的位置信息（运行时申请）。
- Android 10+ 使用 MediaStore 写图，无需存储权限。

## 设备兼容性说明

同时打开前置 + 后置摄像头依赖硬件的 `concurrent camera` 能力（API 30 起官方支持）。部分机型仅允许同时打开同一 logical 摄像头组下的多个物理摄像头（如广角+长焦），不支持前+后同时。此时 App 仍会对所选摄像头尽力并行打开，失败的部分会跳过并在状态中提示，其余成功镜头仍会合成。
