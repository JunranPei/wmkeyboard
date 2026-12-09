# LibIME 接入验证

2026-12-09。结果与日志沿用仓库 `build/diagnostics`。

| 项目 | 验证层级 | 状态 | 证据 |
| --- | --- | --- | --- |
| ARM64 原生库 | NDK r28b 编译链接 | 通过 | `libime-android-build-final.log` |
| ARM32 原生库 | NDK r28b 编译链接 | 通过 | `libime-arm32-build-final.log` |
| 全拼接入与服务模型加载 | Kotlin 编译 | 通过 | `libime-kotlin-build.log`，`libime-final-build.log`，`integration-apk-verify.log`（三档 `PinyinDecodingMode` 默认 `ORIGINAL` 与 `LanguageKeySwipe` 互斥重构后重编） |
| 输入映射及 `:core:input` 单元测试 | JVM 单元测试 | 通过（17 类 / 143 用例） | `integration-apk-verify.log`，`core/input/build/test-results/testDebugUnitTest`（含 `LibimeSpellingTest` 8 项） |
| 应用模块全量单元测试 | Gradle `:app:testEnDebugUnitTest` | 编译阻塞（既有代码可见性错误） | `libime-app-unit-latest.log`（`:core:plugins:buildHostPython` 通过；`ChinesePopupTextTest.kt` 引用 `:feature:ime` `internal fun literalChinesePopupText` 报错；重构后独立 `JUnitCore` 运行 `SmileBoardSettingsTest` + `PinyinGraphTest` 为 `OK (26 tests)`；此前全量 Pinyin 回归子集 `JUnitCore` 为 `OK (132 tests)`，见 `libime-legacy-regression-current.log`） |
| 应用 APK 与 Android 测试包 | Gradle 编译打包 | 通过 | `integration-apk-verify.log`（`assembleEnDebug` 与 `assembleEnDebugAndroidTest` 在重构后重编通过） |
| 生产 Kotlin 与真实 JNI 模型的候选、前缀、失败恢复 | Linux 主机集成 | 通过（42 项断言） | `integration-host-verify.log`（最新代码后重跑 `run-host.ps1`） |
| APK 的模型解包、Android JNI 加载和 CJK 仪器测试 | Android 仪器测试（重构前基线） | LibIME 7 项通过；CJK 全包 48/50 通过 | `libime-cjk-androidtest-latest.log`（重构为默认 `ORIGINAL` 前基线；`LibimeIntegrationTest` 7/7 通过；`CjkDictPackE2ETest.testCatalogMetadata` 16 vs 17、`CjkPinyinE2ETest.testP1_7_BackspaceEditingBuffer` 在默认开启增强解码时失败）；`libime-ui-keyrows-latest.log`（`KeyRowsVisibilityTest` 3/3 通过） |
| 实际键盘点击、滑动轨迹与输入框提交 | Android 界面 | 已测（收起态与展开态分组；含无旧词库滑行条件限制） | `Medium_Phone`（`720x1600`，`local.candidateprobe/.Probe`）：仅随包 LibIME 资产时点击 `liqnbijiaoda`→`脸比较大`、点击候选 `心乱`/`拟好` 正常提交；展开候选面板后左侧音节分组与单字过滤可用（`liqnbijiaoda` 分出 `lin`/`lian`/`li`/`ling`/`liu` 等组，`lian`+`Single` 过滤出 `连`/`脸`/`练`，点选 `练` 提交并保留 `bijiaoda` 续选 `比较大` 合成 `练比较大`；`xunluan` 分出 `xun`/`xin`/`cun`/`zun`/`dun`，切至 `xin` 组点击网格 `新六安` 准确提交）；但 `ensurePinyinGlide()` 在 `CjkDictionaries.pinyin` 为空时直接返回导致未下载旧词库时滑行无输出；加载 `pinyin_v2.tsv` 后四段滑行 `lian`+`qi`+`ba`+`zao`→`乱七八糟` 提交成功 |

Android 测试源文件为 `app/src/androidTest/java/com/wasimaster/wmkeyboard/cjk/LibimeIntegrationTest.kt`。本次未改版本号，未提交或推送。
