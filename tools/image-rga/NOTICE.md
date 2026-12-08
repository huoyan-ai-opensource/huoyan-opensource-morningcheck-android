# 第三方来源与许可材料

`native/include/`、`app/src/main/jniLibs/arm64-v8a/librga.so` 及 `libc++_shared.so` 原样复制自同级 `huoyan-opensource-receipt-android/tools/image-rga/` 和 `app/src/main/jniLibs/arm64-v8a/`，未从设备提取。头文件为 Rockchip RGA `1.10.5_[8]`，保留各文件 Rockchip Electronics Co., Ltd. 版权与 Apache License 2.0 声明。标准许可正文见 `licenses/Apache-2.0.txt`。

匹配预编译 `librga.so` SHA-256 为 `E0BE2934482AE780DBC2CD803A36730348C1C575D632CDE2D1E3CDCF62C945F7`。原始本地随库未发现独立二进制 LICENSE/NOTICE；此处记录实际来源，不把头文件 Apache 声明作为已核实的预编译库再分发授权。正式发布沿用并核实宿主既有二进制授权及所需随附声明。

`libc++_shared.so` SHA-256 为 `33F661FC80C90913FE365A2BB6EE0BB7ED4C01B9C797FCECF1E60070E00019D6`，原始来源为 Android NDK `25.2.9519653/toolchains/llvm/prebuilt/windows-x86_64/sysroot/usr/lib/aarch64-linux-android/`。本机 NDK 完整 `toolchains/llvm/prebuilt/windows-x86_64/NOTICE` 与 `sources/cxx-stl/llvm-libc++abi/LICENSE.TXT` 原样保留在 `licenses/NDK-LLVM-NOTICE.txt`、`licenses/LLVM-libcxxabi-LICENSE.txt`。

`RgaYuvFrameConverter.java`、`huoyan_morningcheck_rga.cpp`、`exports.map` 与复建脚本是晨检独立三平面桥的本轮项目源码；借鉴收菜 virtual staging 调用方式，不携带收菜仅支持 NV21 的桥二进制。本轮未编译新桥、运行测试或进行设备验证。
