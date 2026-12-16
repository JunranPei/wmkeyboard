# LibIME 拼音解码

全拼的增强解码使用 LibIME 1.1.18 的拼音图、KenLM 三元模型与 N-best 候选。现有增强解码开关控制这条通路；双拼、关闭增强解码或关闭简拼时沿用原解码器。LibIME 未成功加载时自动回退。

`core/input/src/main/assets/libime` 随包提供词库与数据版权文件。KenLM 权重由拼音设置按需下载，校验 SHA-256 后放入 `files/cjk/libime-1.1.18/zh_CN.lm`。旧版已安装的同版本文件可继续使用。

`LibimePinyin` 串行管理模型句柄。替换模型失败保留旧句柄；关闭或成功替换会使候选缓存失效。每次查询创建独立上下文，传入光标前的词，不调用 LibIME 的学习或保存接口；应用已有的学习和候选调整继续由 `CjkLearning` 处理。

原始拼音、带权滑动备选、现有拼音图的换序和增删修正共同参与评分。自然对数的输入惩罚与 LibIME 的 log10 分数先统一单位，再排序去重。备选拼写最多 24 条，其中图修正最多 8 条。修改过的输入保留原始消费位置，选择变长笔画中的前缀时用修正后的剩余拼音恢复 composing buffer。旧词库的个人词和前缀候选作为补充保留。

## 构建

Android 最低 API 24，使用 NDK r28b、C++20、静态 libc++，两个发布 ABI 均提供预编译库。库使用 16 KiB ELF 段对齐。正常 Gradle 打包使用 `core/input/src/main/jniLibs`；原生构建加入 `native/gates.json` 的基础库列表，可由 F-Droid 的源代码构建流程重建。

```bash
ANDROID_NDK=/path/to/ndk native/libime-jni/build.sh
```

依赖固定为下列提交。

| 依赖 | 提交或摘要 |
| --- | --- |
| LibIME 1.1.18 | `53df6a248793f9a00c1769e658630de313f3e419` |
| KenLM 子模块 | `4cb443e60b7bf2c0ddf3c745378f76cb59e254e5` |
| Fcitx Utils 5.1.25 | `373a3ad4983ac07054d6ce3967a59c356af942ec` |
| Zstd 1.5.7 | `f8745da6ff1ad1e7bab384bd1f9d742439278e99` |
| Boost 1.92.0 CMake 压缩包 SHA256 | `9bed76128d4e46755dbe818487788c6fceb6f72b378f4daa49b7e1e600d9088d` |

本机使用 `D:\.gradle\smileboard-libime-src` 的这些检出以及 Debian Boost 1.92.0 头文件。CMake 直接编译上游 Core、Pinyin、KenLM 与所需的 Fcitx Utils 源文件。`build.sh` 对 LibIME 应用 `segmentgraph-check.patch`，让拼音图比较和词典前缀匹配在多条切分路径汇合时只处理同一位置一次。

上游编译依据包括 [LibIME Core](https://github.com/fcitx/libime/blob/1.1.18/src/libime/core/CMakeLists.txt)、[Pinyin](https://github.com/fcitx/libime/blob/1.1.18/src/libime/pinyin/CMakeLists.txt) 及 [Fcitx5 Android 接入](https://github.com/fcitx5-android/fcitx5-android/blob/master/lib/libime/src/main/cpp/CMakeLists.txt)。LibIME、Fcitx Utils 和模型数据使用 LGPL-2.1-or-later；完整第三方通知放在 `app/src/main/assets/licenses/libime-third-party.txt`。

## 验证入口

`LibimeSpellingTest` 检查原始输入保留、变长前缀、多笔画映射、证据冲突和非法权重。`LibimeIntegrationTest` 使用已安装的 KenLM 权重与 APK 内的 JNI，检查句子纠错、简拼、换序、前缀消费、滑动备选、模型失败与恢复。

`prepare-host.sh`、`run-host.ps1`、`run-host.sh` 是当前独立对测 Debian 环境的可选主机验证入口。它们运行生产 Kotlin composer 与此 JNI 源码，链接 Debian 的 LibIME 1.1.18；不加载旧 Rust 词库，不验证 Android 的资源安装与设备界面。

实测状态与证据见 [VALIDATION.md](VALIDATION.md)。
