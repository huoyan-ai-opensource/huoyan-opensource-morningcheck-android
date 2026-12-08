# 晨检 Camera2 原尺寸 RGA 可选转换

`RgaYuvFrameConverter` 只用于 `CameraSource.Run.consumeImage` 的 `YUV_420_888 → RGB888`。UVC 已输出 RGB，不经过此后端。App/JAR/SDK 版本、公共 API、相机分辨率选择、预览、镜像和业务裁剪保持原路径。

## 与收菜桥的差别

复用同级收菜工程的 RGA `1.10.5_[8]` 头文件、`librga.so`、NDK 25 的 `libc++_shared.so` 和 virtual 地址调用方式。收菜已编译桥只支持紧凑 NV21 数组，不能读取 Camera2 三平面，因此晨检使用独立 `libhuoyan_morningcheck_rga.so` 与 JNI 类，不复制冒用收菜桥二进制。

JNI 直接借用三个 DirectByteBuffer，显式传递各自的 position、limit、rowStride、pixelStride 和 Image crop。缓冲只在当前 Image 未关闭时同步访问，不修改输入或缓冲游标，不缓存相机地址。先检查 Java limit 和原生 capacity，再读取最后一行有效字节，不能假设平面末尾存在行 padding。

由于三个相机平面未必连续，RGA 使用复用的普通对齐 staging：Y 按真实步长读取并对齐原 CPU 的最低黑位；相邻 UV/VU 直接按行复制并沿用其格式，独立 U/V 只在原生 staging 合并为 UV。不先构造 Java NV21，也不把必要的 staging 称为零拷贝。颜色转换两侧有效矩形严格同宽高、BT.601 limited，仅输出 RGB888。0/90/180/270 度归正在去 padding 的输出拷贝中完成，语义与原转换器一致；90/270 度仅交换宽高，不缩放。镜像和用户采集范围仍由后续 `CameraImageOptions` 原逻辑处理。

## 启用和回退

- API 23+、arm64 的真实 64 位进程才懒加载本桥。主线程不加载或转换；不按板卡名称猜支持，硬件自检失败即回退，不查找系统/vendor 的其他 librga。
- 仅尝试偶数 crop 起点及宽高、宽高不超过 4096、至少 320×240 像素且三个直接平面均有足够有效字节的输入；其他输入完整交还未修改的 `YuvFrameConverter`。
- 首次加载用带非零 position、crop、行 padding、pixelStride=1/2 的非正方形四色图检查全部四种旋转，RGB 每通道差值不超过 4；这只是运行门禁，不替代实际设备验收。
- 每个采集 Run 对每种尺寸/旋转/步长/crop 布局，在前三个实际帧交替执行原转换和 RGA，逐字节比较结果，并记录各自转换总耗时。包含 JNI、staging、同步硬件调用、去 padding 与旋转；不把首次加载和合成图检查计入帧转换。探测期间交付原 CPU 输出，合计至少节省 20% 才持续使用候选。此门禁是短样本判定，不等于持续性能基准。
- 小画面、布局不支持、色差超界或收益不足继续原转换；布局改变重新判定。链接、JNI、驱动或分配失败则停用整个进程的可选后端，本帧回退，不返回半成品。

## 线程与内存

帧转换、收益判定及 Run 退出时释放均在现有相机 HandlerThread；不新增队列，不保留 Image，不改变 latest-frame 与 500ms 采集节流。每个返回帧仍拥有独立的紧凑字节数组，可供异步消费。原生 mutex 串行保护全进程唯一 staging 与释放入口；只使用 `wrapbuffer_virtualaddr_t`，不新增显式 import 句柄。尺寸变化、停用、收益不足及 Run 退出释放 staging。另一相机 Run 可以安全继续转换并按需重建缓存；实际驱动映射生命周期仍需设备证据。

## 总入口复建与核对

本轮仅交付源码和两个匹配依赖，未运行 native/Gradle 构建、测试或设备操作。新增平面入口必须先复建晨检桥，不能用收菜原桥替代：

```powershell
.\tools\image-rga\build.ps1
```

脚本固定复用本机 NDK `D:/AndroidSDK/ndk/25.2.9519653`，校验依赖 SHA-256，正式输出 `app/src/main/jniLibs/arm64-v8a/libhuoyan_morningcheck_rga.so`，不联网下载或生成项目内临时报告。Java/Gradle 工具链仍遵循工作区 JDK17 与 `D:/Gradle` 约定。未复建、库未打包或设备不支持时会安全退回 CPU，但不代表 RGA 已启用。

之后由总入口统一编译 App，核对 APK 中三个 arm64 库及 JNI 导出。最小效果核验应包含：真实 Camera2 640×480 与另一个原尺寸、平面像素步长 1/2、不同 position/limit/rowStride、crop、四种旋转、前后摄/镜像与用户范围；比较 RGB 通道、输出字节数与方向，查看候选收益日志。另核对奇数 crop/尺寸、非 Rockchip、非 arm64、缺库/失败回退和关闭/重开、并行采集释放；UVC 继续直接 RGB。运行时门禁和 static diff 不构成这些项已通过的声明。

`consumer-rules.pro` 供未来启用混淆时显式接入，当前 App 未启用混淆。第三方来源和原始许可见 `NOTICE.md` 与 `licenses/`；复用库不沿用收菜桥的设备验证结论。
