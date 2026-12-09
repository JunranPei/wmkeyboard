# LibIME 独立对测

本工具比较当前生产解码器与 LibIME 的独立运行结果。2026-12-09 的实测见 [RESULTS.md](RESULTS.md)。所有大文件和原始结果保存在 `D:\.gradle\smileboard-libime-benchmark`。

## 环境与输入

- Windows PowerShell、Python、Java，以及 WSL `Ubuntu-20.04` 的 root 用户。
- 当前工程已编译的 Kotlin 类、`D:\.gradle\smileboard-pinyin-host-test\runtime-final.txt` 记录的依赖、该目录中的真实拼音词库与二元模型。
- 当前 Rust 引擎的 Windows 主机 JNI 库 `D:\.gradle\smileboard-rust\host-target\release\wm_engine_jni.dll`。
- 测试语料沿用 `D:\.gradle\smileboard-pinyin-host-test\pinyin_eval.tsv`。首轮文件 SHA256 为 `9ffda3d97148292277696a014c9923097ed516272311eeb6cad884300e94c3ec`。该文件头登记来源为 Tatoeba 中文句和 Leipzig `zho_wikipedia_2018_10K`。

这些主机测试前置文件沿用当前工作区，首次在其他机器运行需要先提供它们。脚本未负责从 APK 导出数据或编译 Android/JNI。

Linux 环境放在 D 盘 ext4 镜像内。Debian 包存在只差大小写的文件名，因此使用 ext4。`prepare_linux.sh` 只在不存在镜像时创建新文件；后续安装复用该镜像。镜像摘要、包版本和模型校验值随结果保存。重新安装时 apt 解析当时的软件包版本；保留的 ext4 镜像保存本次实际环境。

## 运行

在仓库根目录运行，结果 TSV 以 UTF-8 输出；PowerShell 7 可直接使用重定向。

```powershell
python tools/libime-benchmark/bootstrap_environment.py
python tools/libime-benchmark/prepare_cases.py
python tools/libime-benchmark/prepare_glide.py
wsl -d Ubuntu-20.04 --exec bash /mnt/d/workplace/SmileBoard/tools/libime-benchmark/prepare_linux.sh
wsl -d Ubuntu-20.04 --exec bash /mnt/d/workplace/SmileBoard/tools/libime-benchmark/run_libime.sh
./tools/libime-benchmark/run_wm.ps1
python tools/libime-benchmark/summarize.py
python tools/libime-benchmark/verify_results.py
```

`bootstrap_environment.py` 查询 Debian unstable-slim 的当前摘要并验证下载层。第一次运行后应保存 `image-manifest.json` 与镜像；新环境可能取得不同包版本。

`run_libime.sh` 在镜像未挂载时自行挂载，退出时卸载自己创建的挂载。`prepare_linux.sh` 退出时卸载 `/proc` 和 `/dev`，环境根挂载可能保留到 WSL 退出；如需立即卸载可执行 `wsl -d Ubuntu-20.04 --exec umount /mnt/d/.gradle/smileboard-libime-benchmark/linux-root`。

## 度量

`cases.tsv` 每行为 ID、类别、原始拼音、期望汉字、来源，共 1,218 行。每隔 10 行抽取旧语料的一条，从第 0 行开始，共 300 条；每条派生原拼音、简拼、邻键替换、相邻字符换序四种输入。另有 18 条诊断样例，其中空输入和连续简拼只检查行为，不计准确率。

邻键替换在位置 1 至 5 中选择第一个符合条件的位置，替换为共用邻键表的第一个字符。换序在位置 1 至 4 中选择第一对不相同且不含分隔符的相邻字符。此确定性变异用于回归比较，不是实际用户错拼分布。

输出为 ID、配置、微秒、排名、汉字、已消费字符数、引擎分数。只有汉字完全相同且消费完整输入才命中。使用前 20 个界面候选的排名，部分消费的候选仍占位。候选生成时间从预热后每条独立查询计时，不包含载入模型、序列化输出或进程启动；每个配置测一轮。

当前引擎启用增强解码与简拼，关闭模糊音、双拼、繁体和用户学习。LibIME 设置 N-best 20，保留默认 beam 20、frame 40，开启 Inner、CommonTypo、AdvancedTypo，分别测试不启用邻键、内置 QWERTY、共用邻键表。三个配置都没有用户学习。

`glide-cases.tsv` 另存 12 条合成滑动输入。额外四列为笔画起点、当前拼写、备选拼写、惩罚，直接调用生产 `appendGlideStroke`；对照行不提供笔画。四个输入分别有无备选、惩罚 -0.5、惩罚 -6.0。LibIME 本次只调用字符串输入 API，没有实现带权滑动笔画适配。

`libime-traces.tsv` 保存诊断输入逐字追加的 129 个前缀。核验脚本检查四个配置的完整覆盖、消费长度、空输入、逐字最终首选与整串输入一致性，以及 12 条合成笔画的完整性。

## 上游依据

- [LibIME 拼音纠错表](https://github.com/fcitx/libime/blob/master/src/libime/pinyin/pinyincorrectionprofile.cpp)，内置同行邻键与自定义映射。
- [LibIME 解码器](https://github.com/fcitx/libime/blob/master/src/libime/core/decoder.cpp)，前向搜索和 N-best 回溯。
- [LibIME 拼音上下文](https://github.com/fcitx/libime/blob/master/src/libime/pinyin/pinyincontext.cpp)，拼音图到候选的处理。
- [LibIME 语言模型](https://github.com/fcitx/libime/blob/master/src/libime/core/languagemodel.cpp)，KenLM 状态与评分。
- [Jia、Zhao 2014](https://aclanthology.org/P14-1142/)，拼音纠错与汉字转换联合解码的论文。

源码链接指向上游 master；本次实际运行 Debian 包版本为 LibIME `1.1.18-1`，完整包清单见原始结果目录。
