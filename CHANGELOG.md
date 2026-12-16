# 更新记录

本文件记录源码的用户可见变化；实际安装包和构建记录以 [GitHub Releases](https://github.com/huoyan-ai-opensource/huoyan-opensource-morningcheck-android/releases) 与 [Actions](https://github.com/huoyan-ai-opensource/huoyan-opensource-morningcheck-android/actions) 为准。App、客户端 JAR、SDK 壳和模型分别版本，配套要求见[兼容表](docs/version-compatibility.md)。

## 2.0.5 — 2026-12-16

- 晨检 App `2.0.5`（`versionCode=7`），配套客户端 JAR `2.1.1`。
- 优化 SDK 长连接与相机图像转换，按原始帧和连接方式选择传图格式。
- 统一安装进度、加载提示和健康证日期弹窗的尺寸。
- 客户端 JAR 2.1.1 支持通过 AIDL 和 WebSocket 上报应用资料，晨检 App 定期更新应用名称及版本信息。

## 2.0.4（2026-12-07）

- App 升级为 `2.0.4`（`versionCode=6`），使用已升级的独立客户端 JAR `2.1.0`，本次不再递增 JAR 版本。
- 英文品牌统一为 `FireEyes`，调整页面、按钮和状态提示的英文术语。
- 界面、弹窗和设置页统一为与开源收菜 App 一致的浅色蓝白风格、字体及圆角；设置行、卡片与底栏采用统一布局。
- 应用字号四档对齐为 85% / 100% / 115% / 130%，标准档为 100%；统一尺寸资源、页头及图标尺寸，横屏主页主入口与功能区比例调整为 28:72。
- 调整 SDK 本机/局域网连接、授权详情和激活码输入界面，增加授权信息手动刷新；云端服务入口移至系统设置并支持刷新状态。
- 相对 `v2.0.3`，配套 JAR `2.1.0` 新增中英文展示配置和只读应用更新查询；App 将实际界面语言传给 SDK，能力及旧 SDK 兼容边界见下节与[兼容表](docs/version-compatibility.md)。
- 本轮未运行测试或设备验收，实际构建及附件核对以Release记录为准。

## 客户端 JAR 2.1.0（2026-12-04）

- 新增 `SdkConfig.withLanguage("zh"/"en")`，晨检 App 将实际界面语言传给 SDK。
- 新增只读 `checkAppUpdate`，由调用方提供应用通道和版本，可按单次请求指定语言，保留原始更新说明及翻译状态。
- AIDL 在原24个方法尾部追加新事务，旧 SDK 中文连接保持兼容；不支持新增查询时明确提示升级 SDK。
- 更新配套 JAR、交付 ZIP 与中英文 Word 接入指南；App 版本保持 `2.0.3`。

## 2.0.3（2026-11-30）

- App 升级为 `2.0.3`（`versionCode=5`），配套客户端 JAR 仍为 `2.0.0`。
- 统一系统设置和补光设置的布局，应用名称显示当前版本。
- 系统设置新增 SDK 和客户端的 APK 下载及安装入口。
- 修复员工无法删除的问题，并在未配置员工时提示摄像头尚未开启。

## 2.0.2（2026-11-20）

- App 版本为 `2.0.2`（`versionCode=4`），配套客户端 JAR 为 `2.0.0`。
- 需要悬浮窗或安装应用权限时，App 会引导用户授权。也可从系统维护手动打开 SDK 权限引导。
- 调整横竖屏弹窗布局，统一界面尺寸资源。

## 2.0.1（2026-10-29）

- App 升级为 `2.0.1`，`versionCode=3`；客户端 JAR 仍为 `2.0.0`，重新构建交付包，不改变公共接口。
- 新增英文界面，按 Android 系统语言偏好选择中文或英文，未配置支持语言时默认中文。
- 页面、弹窗、状态提示、晨检语音和引导动画补齐英文，保留原有数据库值、筛选条件和 SDK 协议。
- 英文 README 使用英文版主页和晨检页截图，公司、场所及设备标识采用虚构示例值。

## 2.0.0（2026-10-29）

- 首次公开发布基线：App `2.0.0`、`versionCode=2`；客户端 JAR 保持 `2.0.0`。两者独立维护，本次版本号一致不代表后续必须同步。
- 补充公开仓库的中英文入口、首次运行、构建、测试、硬件及问题反馈说明。
- 补充 GitHub Issue/PR 模板与仅手动触发的检查、发布配置，仓库为 [huoyan-ai-opensource/huoyan-opensource-morningcheck-android](https://github.com/huoyan-ai-opensource/huoyan-opensource-morningcheck-android)。
- 统一客户端中英文 Word 指南命名，交付 ZIP 与 Release Assets 要求同名同内容，并提供附件摘要。
- 原生 Activity/XML 晨检客户端，包名 `cc.huoyan.opensource.morningcheck`。
- 员工、部门、人脸录入、自动与连续晨检、本地记录和采集照片。
- Camera2 / USB UVC、串口测温及算法模式切换、串口/GPIO 补光、语音与密码退出。
- 独立客户端 JAR `2.0.0`，支持本机 AIDL 和本机/局域网 WebSocket；App 显式引用已打包 JAR。
- 记录与照片目前仅保存本机，不提供记录上传、补充照片或在线 App 更新。

先推送本版本源码，再创建 tag 和 Release；实际交付以 Release 中的附件及摘要为准。发布说明另行记录实际构建提交、SDK/模型版本、真实硬件验收与升级方式，不将以上源码说明当作完整真机验收结论。
