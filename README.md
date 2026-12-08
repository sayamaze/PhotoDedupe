# 重复照片清理（PhotoDedupe）

专为 **vivo 手机与平板（Android 16+ / API 36）** 设计的本地安全重复照片清理 App。

## 核心特性

1. **100% 完全相同文件查重（零误删相似照片）**
   - 第一步：通过 `MediaStore` 排除回收站和写入中的文件，按精确字节大小（`SIZE`）快速初筛。
   - 第二步：对大文件进行首尾 64KB 边缘指纹预过滤，剔除明显不同的文件。
   - 第三步：对候选文件流式计算完整 **SHA-256** 哈希，确保仅在文件内容 100% 完全一致时才归为同一重复组。
2. **安全清理机制**
   - 默认调用系统 `MediaStore.createTrashRequest`，将重复照片移入系统相册「最近删除」（30 天内可随时恢复）。
   - 每组默认保留 1 张（支持「优先保留相机原图 `DCIM/Camera`」「保留最早」「保留最新」策略），防止误删全部副本。
3. **vivo 手机与平板自适应界面**
   - **手机（窄屏）**：单栏卡片 + 横向照片对比条 + 全屏双指缩放对比预览。
   - **平板（宽屏 `>= 720dp`）**：左侧重复组列表 + 右侧大图网格详情对比双栏布局。
4. **Android 16 权限兼容**
   - 支持 `READ_MEDIA_IMAGES` 完整授权与 `READ_MEDIA_VISUAL_USER_SELECTED` 部分授权提示，全面适配 Edge-to-Edge 沉浸式显示与动态取色。

## 目录结构

- `app/src/main/java/com/photodedupe/app/model/PhotoItem.kt`：照片、重复组与保留策略模型
- `app/src/main/java/com/photodedupe/app/engine/PhotoDedupeEngine.kt`：大小预筛 + 边缘采样 + 全量 SHA-256 查重引擎
- `app/src/main/java/com/photodedupe/app/data/MediaStorePhotoRepository.kt`：Android `MediaStore` 查询、缩略图/降采样大图加载、系统回收站与删除授权封装
- `app/src/main/java/com/photodedupe/app/ui/`：ViewModel、Material 3 主题、手机/平板自适应界面与全屏对比弹窗
- `app/src/test/java/com/photodedupe/app/engine/PhotoDedupeEngineTest.kt`：查重引擎与保留策略单元测试

## 如何编译并安装到 vivo 手机 / 平板

> 注：本工程配置为 `compileSdk = 36`、`targetSdk = 36`、`minSdk = 33`，需在安装有 **JDK 17+** 与 **Android SDK 36** 的环境中编译。

### 方式一：使用 Android Studio（推荐）
1. 在 Mac 上安装并打开 **Android Studio（Meerkat 2024.3.1 或更高版本）**。
2. 选择 **Open**，打开本目录。
3. 等待 Gradle Sync 自动下载依赖并安装 Android 16 (API 36) SDK（若提示安装 SDK Platform 36，按提示确认即可）。
4. 连接 vivo 手机或平板：
   - 在设备「设置 → 关于手机/平板 → 版本信息」连续点击「软件版本号」开启开发者模式。
   - 进入「设置 → 系统管理 → 开发者选项」，开启 **USB 调试** 和 **USB 安装**。
5. 在 Android Studio 顶部设备列表选中你的 vivo 设备，点击 **Run (▶)** 即可直接安装运行；也可点击 **Build → Build Bundle(s) / APK(s) → Build APK(s)** 生成 `.apk` 文件发送到手机和平板安装。

### 方式二：命令行编译单元测试与 APK
```bash
# 运行核心查重引擎单元测试
gradle testDebugUnitTest

# 编译 Debug APK
gradle assembleDebug

# 通过 adb 安装到已连接的 vivo 设备
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
