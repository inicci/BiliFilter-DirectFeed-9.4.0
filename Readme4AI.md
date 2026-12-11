# Readme4AI · BiliFilter DirectFeed 9.4.0

这份文档用来接手 **B 站 9.4.0 免 Root 共存版**的源码。首页推荐和竖屏 Story 仍由 B 站原生客户端显示，过滤发生在原生页面消费推荐列表时。规则由另一个 APK 保存。两个 APK 的项目源码、构建工具和测试都在同级 `work/` 下。

按步骤准备环境、生成签名、打包和安装，请看同目录的 [README.md](README.md)。本文给出实际构建入口、两端的数据流，以及 **40 个文件**中每个显式定义的类型、方法、函数和对应行号。

## 从问题找到源码

| 想查什么 | 第一个入口 | 接下来追踪 |
| --- | --- | --- |
| 如何从 9.4.0 原包得到两个 APK | [build_original.py](#src-build-original-py) 的 `build` | [build_native.py](#src-build-native-py) 给出两端源码清单。[原 README 的构建步骤](README.md#build) 给出外部工具、签名与清单样本的准备方法。 |
| 设置里新加的词何时对客户端生效 | [SettingsActivity.kt](#src-settingsactivity-kt) | 保存 → [RuleStore](#src-rulestore-kt) → [RuleProvider](#src-ruleprovider-kt) → [ConfigClient](#src-configclient-kt) → [FilterEngine](#src-filterengine-kt)。 |
| 一张首页卡片为什么消失或被保留 | [HomeBatch.kt](#src-homebatch-kt) 的 `filter` | [HostCardSignals](#src-hostcardsignals-kt) 读原生字段，[CardCategory](#src-cardcategory-kt) 归类，[FilterEngine](#src-filterengine-kt) 检查分类、标题与作者。 |
| 首页设为每次抓 25 张，为什么屏幕上数量不同 | [RawHomePaging.kt](#src-rawhomepaging-kt) 的 `RawBudget.receive` 与 `response` | [Feed940](#src-feed940-kt) 的 `homeParams` 写请求量，`homeResult` 分别交回显示列表和原始数量。 |
| 从某个视频进入 Story 时，哪些条目会留下 | [StoryItems.kt](#src-storyitems-kt) 的 `StoryItems.filter` | [StoryHook](#src-storyhook-kt) 识别本次入口、交付批次并决定补页，[CircuitBreaker](#src-circuitbreaker-kt) 限制连续追加。 |
| 官方底包究竟改了哪里 | [NativeSites.java](#src-nativesites-java) 与 [BuildFeed940.java](#src-buildfeed940-java) | [UpdateFeedArchive](#src-updatefeedarchive-java) 写入底包副本，[VerifyFeed940](#src-verifyfeed940-java) 对照原 DEX 与最终 DEX。 |
| 从哪里看上次客户端退出的原因 | [NativeExit.kt](#src-nativeexit-kt) 的 `NativeExit.last` | [RuntimeStatus](#src-runtimestatus-kt) 汇总，设置页显示。已有诊断文本可用 [CheckSavedNativeTrace](#src-checksavednativetrace-java) 按 PID 验证提取结果。 |

## 构建与运行边界

| 部分 | 当前版本及输入 | 输出或运行位置 |
| --- | --- | --- |
| 官方底包 | 单 APK，版本 `9.4.0`，versionCode `9040200`，渠道 `html5_share_source_qqchat`。输入 SHA-256 为 `77164d8869e613d5838e93e1f246ad3e9e668cb7d1196aaa6cf67fdd780ee6d1` | 提供 B 站原有的类、界面、资源和原生库。仓库中可编辑的源文件列在下文。 |
| 规则 APK | `build_native.py` 的 `COMPANION` 选取 6 个 Kotlin 文件，配合专用 Manifest 编译 | 包名 `dev.tongyu.bilifilter.coexist.settings`，版本 `0.2.6` / code `8`。保存规则、提供 IPC、显示运行回执。 |
| 修改后的客户端 | `HELPER` 选取 17 个 Kotlin 文件，经 R8 生成 `classes31.dex`。首页与 Story 共 11 个宿主方法接入该 DEX 的 15 个直接回调 | 包名 `dev.tongyu.bilifilter.client`。5 个首页方法在 `classes11.dex`，6 个 Story 方法在 `classes15.dex`。 |
| APK 内的其他改动 | 共存版同时写入 `AndroidManifest.xml`、`assets/dexopt/baseline.prof`、`assets/dexopt/baseline.profm` | 结合上述两个既有 DEX，共替换 5 个既有 ZIP 条目、增加 1 个 DEX。成品使用官方底包的 `resources.arsc` 和原生库，并以项目证书签名。 |

**从交付文件夹构建。** 在能看到原 APK 和 `work/` 的目录运行。先按原 README 准备 Python 3.11+、JDK、Android SDK 35 / Build Tools 36.0.0、Kotlin、Walle、`org.json`、两个 APK 共用的签名密钥和 `work/coexist/client-base.apk` 清单对照样本。只有官方包时，原 README 的「方法 B」可生成此样本。[准备环境与样本](README.md#build)

```powershell
$stock = (Resolve-Path '.\00-Bilibili-Official-9.4.0.apk').Path
$stage = Join-Path $PWD 'out\coexist'
python -u .\work\coexist\direct-feed-r3\build_original.py $stock $stage --coexist
if ($LASTEXITCODE -ne 0) { throw 'DirectFeed build failed' }
```

构建产物是 `$stage\01-BiliFilter-Rules-0.2.6-Native.apk` 和 `$stage\DirectFeed-9.4.0-Coexist-Layout-QA.apk`。交付文件夹把它们分别命名为 `01-BiliFilter-Rules-0.2.6.apk` 和 `02-BiliFilter-DirectFeed-9.4.0-Coexist.apk`。源码单独解压时，将 `$stock` 指向实际的官方包即可。[打包与交付命名](README.md#assemble)

**在手机上追一条规则。** 打开「B站过滤规则（共存）」保存关键词后，`RuleStore` 更新 SQLite 并发送变更通知。客户端的 `ConfigClient` 从同签名的 `RuleProvider` 读配置，刷新内存里的规则快照。下次首页或 Story 处理新批次时使用该快照。冷启动尚未取得配置时先让内容通过。默认标题词、正则和 UP 主名单为空，类别勾选单独生效。

**在首页追一次刷新。** 例如目标设为 25，当前网络批次有 10 张、隐藏 2 张，原生页面收到 8 张，`RawBudget` 记 10 张，还差 15 张。分页器按请求对象、页面绑定和版本号识别本轮响应，等原生列表可见且空闲后才尝试追加。默认目标为 12，可设 1–100。Story 用剩余未看且可播放的视频数量决定追加，阈值为 2，可设置的连续追加上限为 1–3，默认 3。

**直播间退出记录。** 使用者已确认，从动态进入直播间时曾出现的闪退已经消失。自有代码中的 `NativeExit` 负责收集上次退出的诊断信息。当前 11 个宿主接入点分布在首页和 Story。这份源码没有把此前的直播间原生锁错误定位到某个具体函数。

**核验一次源码改动。** 完整构建会检查签名及布局、比较宿主 DEX，再运行 JVM 回归。保留刚构建的阶段目录后，可单独重跑下列样本。它读取 `$stage\feed.jar`，修改 Kotlin 后需先重建这个 JAR。原 README 记录的该版基线为 82 条 JVM 断言。手机上的首页刷新和 Story 滑动另有实机验证步骤。[构建检查与实机步骤](README.md#verify)

```powershell
python .\work\coexist\direct-feed-r3\verify_native.py $stage --fixtures
```

## 源文件索引

下表可跳到每一组。文件标题下的相对路径可直接打开源码。表内行号按交付快照从 1 开始。函数签名保留形参名和所属类型，Python 局部函数列在外层函数名下。`anon@行号` 标识匿名实现。数据类和 Java record 自动生成的成员由类型说明涵盖。两个配置文件按声明块说明。

| 部分 | 文件数 | 文件入口 |
| --- | ---: | --- |
| [构建两份 APK 与改写宿主](#group-build) | 11 | [build_original.py](#src-build-original-py) · [build_native.py](#src-build-native-py) · [AndroidManifest.xml](#src-androidmanifest-xml) · [prepare_client.py](#src-prepare-client-py) · [validate_pair.py](#src-validate-pair-py) · [baseline_profile.py](#src-baseline-profile-py) · [build.py](#src-build-py) · [NativeSites.java](#src-nativesites-java) · [BuildFeed940.java](#src-buildfeed940-java) · [UpdateFeedArchive.java](#src-updatefeedarchive-java) · [build.gradle.kts](#src-build-gradle-kts) |
| [设置、存储与跨进程通信](#group-config) | 7 | [SettingsActivity.kt](#src-settingsactivity-kt) · [RuleStore.kt](#src-rulestore-kt) · [RuleProvider.kt](#src-ruleprovider-kt) · [ConfigClient.kt](#src-configclient-kt) · [RuntimeStatus.kt](#src-runtimestatus-kt) · [NativeExit.kt](#src-nativeexit-kt) · [ProviderOnly.kt](#src-provideronly-kt) |
| [共享规则与匹配引擎](#group-engine) | 3 | [FilterEngine.kt](#src-filterengine-kt) · [CardCategory.kt](#src-cardcategory-kt) · [CircuitBreaker.kt](#src-circuitbreaker-kt) |
| [原生首页与 Story 回调](#group-host) | 9 | [Feed940.kt](#src-feed940-kt) · [FeedMethods.kt](#src-feedmethods-kt) · [FeedPoints.kt](#src-feedpoints-kt) · [KnownBili940.kt](#src-knownbili940-kt) · [HostCardSignals.kt](#src-hostcardsignals-kt) · [HomeBatch.kt](#src-homebatch-kt) · [RawHomePaging.kt](#src-rawhomepaging-kt) · [StoryItems.kt](#src-storyitems-kt) · [StoryHook.kt](#src-storyhook-kt) |
| [构建验收与诊断](#group-verify) | 6 | [verify_native.py](#src-verify-native-py) · [NativeRegression.java](#src-nativeregression-java) · [VerifyFeed940.java](#src-verifyfeed940-java) · [verify.py](#src-verify-py) · [dexinspect.py](#src-dexinspect-py) · [CheckSavedNativeTrace.java](#src-checksavednativetrace-java) |
| [历史对照实验与仍在使用的工具](#group-history) | 4 | [build_r1_original_id_trial.py](#src-build-r1-original-id-trial-py) · [build_r1_resource_trial.py](#src-build-r1-resource-trial-py) · [build_channel_trial.py](#src-build-channel-trial-py) · [MatchDownloadChannel.java](#src-matchdownloadchannel-java) |

**行号口径**　下文覆盖 76 个类型、单例及匿名对象定义，269 个显式函数或方法（含显式 Java 构造函数），另列 5 个属性访问器和 1 个初始化块。配置表按源码行列出。

<a id="group-build"></a>

## 构建两份 APK 与改写宿主

先读 `build_original.py` 和 `build_native.py`，再按需进入清单转换、DEX 改写和归档核验。

<a id="src-build-original-py"></a>

### build_original.py

[work/coexist/direct-feed-r3/build_original.py](work/coexist/direct-feed-r3/build_original.py)

本版从官方 APK 编译成对可安装 APK 的主入口。命令行形参为 stock、stage 和可选的 --coexist。

共存模式先绑定官方输入摘要及签名，再编规则 APK 和客户端 helper、处理两份宿主 DEX、重编启动配置、改 Manifest、增量写 ZIP、签名并核验渠道。最后用实际输出名启动完整回归并返回客户端 APK 路径。

本文件以 Python 模块级函数组织。

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L22 | `original_sources(folder, stock)` | 为原包名对照构建生成 RuleStore.kt、KnownBili940.kt、规则 Manifest 的临时副本。校验替换次数，更新基线长度与摘要，返回源路径到临时路径的映射。共存构建直接用原项目源码。 |
| L42 | `check_result(stock, result, changes, companion, stage, coexist)` | 核对两端签名、客户端对齐、条目集合、修改项内容、未动项的偏移/压缩/摘要和 ZIP 完整性。再比较预期清单、路由以及两端互相可见的包名。 |
| L69 | `check_result.declarations(path)` | check_result 内的局部函数。把解析的 Manifest 统一成标签名、父标签名和属性的有序列表，便于结构对照。 |
| L86 | `build(stock, stage, coexist=False)` | 协调整个构建流程。调用 build_settings、compile_sources、integrate、build_profiles、清单转换、UpdateFeedArchive 和签名工具，然后执行 add_channel、check_result、verify 并打印成品摘要。 |

<a id="src-build-native-py"></a>

### build_native.py

[work/coexist/direct-feed-r3/build_native.py](work/coexist/direct-feed-r3/build_native.py)

决定哪些 Kotlin 文件进入规则 APK 或客户端过滤 DEX，并提供本版规则应用和两个宿主 DEX 的编译步骤。

HELPER 显式选取客户端的 17 个文件，COMPANION 选取规则 APK 的 6 个文件，两份清单有交集。CLI 的 settings 可独立编规则应用。当前最终客户端从 build_original.py 调用这里的构件，host/all 则沿旧共存基线重新装配。

本文件以 Python 模块级函数组织。

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L25 | `build_settings(work, manifest_file=None, sources=None)` | 使用规则 Manifest 做 aapt2 link，编 Kotlin 并由 R8 产生 classes.dex，保留设置 Activity 和 Provider。合入资源 APK、对齐、签名，检查证书、唯一 Activity 和无 uses-permission 声明，返回规则 APK 路径。 |
| L56 | `integrate(work)` | 从输入客户端提取 classes11.dex 与 classes15.dex 到 base/，编译 BuildFeed940 和 NativeSites，再调用 NativeSites.main 写到 new/，返回新 DEX 所在目录。 |
| L69 | `host(work)` | 旧共存基线路径。核验基线摘要和证书，设置本版源码/DEX 清单，编 helper、改写宿主、组装签名并执行归档检查。规则 APK 须已在同一阶段目录。 |

<a id="src-androidmanifest-xml"></a>

### AndroidManifest.xml

[work/coexist/direct-feed-r3/AndroidManifest.xml](work/coexist/direct-feed-r3/AndroidManifest.xml)

规则 APK 专用 Android 清单，定义桌面入口、可见的客户端包和跨应用规则服务。

build_native.build_settings 将其交给 aapt2。Android 根据清单启动 SettingsActivity、按 authority 找到 RuleProvider。两个组件的具体实现分别位于同名 Kotlin 文件中。

此文件声明 Android 组件，类与方法的实现在对应 Kotlin 源文件中。

| 位置 | 声明 | 实际作用 |
| --- | --- | --- |
| L1 | `manifest` | 规则应用包名为 `dev.tongyu.bilifilter.coexist.settings`。 |
| L2 | `queries/package` | 将 `dev.tongyu.bilifilter.client` 列入包可见性查询，用于授权与识别宿主。 |
| L3 | `application` | 桌面名称为“B站过滤规则（共存）”，使用系统 Material 浅色主题，关闭应用备份。 |
| L4–6 | `SettingsActivity`、`MAIN/LAUNCHER` | 将设置界面声明为可从桌面启动的导出 Activity，软键盘出现时调整布局大小。 |
| L7 | `RuleProvider` | 注册 `dev.tongyu.bilifilter.coexist.settings.rules`，允许 URI 授权。实际调用鉴权见 `RuleProvider.call`。 |

<a id="src-prepare-client-py"></a>

### prepare_client.py

[work/coexist/prepare_client.py](work/coexist/prepare_client.py)

负责共存版客户端的 Android 身份与二进制清单。当前 DirectFeed 构建从本文件调用 `clone_manifest`。文件本身也保留了一条早期共存基线构建路径。

先收集官方清单中的组件、权限、Provider 和链接声明，再在二进制 XML 中改写包名与可见性。只有单独执行此脚本的旧流程还会修改资源表的包名。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L28 | 类 `ManifestStrings` | 封装本版本清单使用的 UTF-16 字符串池，维护字符串顺序与反向索引，供后续属性改写复用。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L18 | `chunks(data, begin)` | 从指定起点按 Android 二进制块头切分数据。校验尺寸与边界，逐个返回块类型及可修改的内容。 |
| L29 | `ManifestStrings.__init__(self, chunk)` | 验证字符串池标志和样式布局，按偏移读取短长度 UTF-16 条目。遇到不支持的布局即停止。 |
| L42 | `ManifestStrings.index(self, value)` | 查已有字符串的索引。新值追加到池尾并登记，保持已有索引稳定。 |
| L48 | `ManifestStrings.encode(self)` | 将字符串重新编码为带终止符的 UTF-16LE 数据，重建偏移表、四字节对齐和字符串池块头。 |
| L61 | `attributes(chunk, pool)` | 遍历一个起始元素块中的属性，返回属性名、可解析的字符串值及属性在块内的位置。 |
| L71 | `own_name(value)` | 把属于官方包名前缀的标识映射到共存包名。其他自定义标识加上共存包名前缀以隔离命名空间。 |
| L77 | `clone_manifest(data)` | 两遍扫描二进制清单，改写包名、桌面名称、Provider authority、自定义权限和相关进程标识，补全相对组件类名，调整规则包可见性，移除对外 BROWSABLE 的过滤器，最后重编码清单。 |
| L159 | `rename_resources(data)` | 在 resources.arsc 的 package 块中定长替换唯一的官方资源包名，命中数量异常时报错。此函数供早期独立基线使用。 |
| L175 | `build(source, dest)` | 独立运行时先核对官方 APK 的 SHA-256，复制 ZIP 条目并排除旧签名，写入改过的清单和资源表。随后验证原 DEX、原生库内容以及归档 CRC。输出共存基线 APK。 |

<a id="src-validate-pair-py"></a>

### validate_pair.py

[work/coexist/validate_pair.py](work/coexist/validate_pair.py)

解析安装包清单、证书和包身份。当前 DirectFeed 复用本文件的解析与核验函数，末尾的 `check` 面向早期 LSPatch 共存发布包。

它把 Android 构建工具的清单输出转换成可遍历的父子元素，再比较两个 APK 的包可见性、组件归属和签名。旧入口还会读取嵌入模块与内部基包并生成双 APK ZIP。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L23 | 类 `Element` | 清单元素数据类。记录标签、父元素和属性字典，允许从 launcher、queries 等子标签向上定位组件。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L29 | `manifest(path)` | 调用 aapt 的 dump xmltree 读取 APK，按文本缩进重建父子关系，解析元素属性并返回按原顺序排列的清单元素。 |
| L53 | `declared_ids(elements)` | 收集应用声明的 Provider authority 与自定义权限标识，分别返回两个集合供冲突检查。 |
| L64 | `cert(path)` | 调用 apksigner 验证签名并打印证书。确认至少一种 v2/v3 签名有效，提取首张签名证书的 SHA-256。 |
| L73 | `sha(path)` | 分块读取整份文件并返回 SHA-256 十六进制摘要，供固定输入及产物比对使用。 |
| L78 | `check(original, client, rules, output, *, client_name=CLIENT_NAME)` | 旧版整体验收入口。对照原版、共存版和设置 APK，核验包名、权限隔离、启动入口、签名与对齐，检查旧版内嵌模块及基包，再生成并校验包含两个 APK 的 ZIP。 |

<a id="src-baseline-profile-py"></a>

### baseline_profile.py

[work/coexist/direct-feed/baseline_profile.py](work/coexist/direct-feed/baseline_profile.py)

重新编码 ART 的启动配置，使被改写后的 DEX 仍可按原先的类和方法符号使用 profile。

从官方底包取 baseline.prof，经 profgen 导出符号规则，组装含新旧 DEX 和 helper 的对照 APK。生成 .prof 和 .profm 后再按新 DEX 导出规则，对比两次集合，把通过的结果交给构建器写回。

本文件以 Python 模块级函数组织。

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L15 | `build_profiles(work, baseline, changed, helper, java, sdk)` | 建立 startup-profile/，构造包含最终 DEX 的中间 APK，运行 dumpProfile、bin 和再次 dumpProfile。若原规则集为空或集合发生变化就终止，否则返回两个 assets/dexopt 文件到新路径的映射。 |

<a id="src-build-py"></a>

### build.py

[work/coexist/direct-feed/build.py](work/coexist/direct-feed/build.py)

当前版本复用的基础构建库，同时保留较早的 DirectFeed R2 独立构建入口。

导入时从 SDK/Kotlin 配置、validate_pair 和 Gradle 模块配置解析工具位置与版本。当前入口主要调用 run、cp、member_digest、tools_cp 和 compile_sources，并替换 KOTLIN_FILES。文件内的旧版 assemble、deliver、build 仍按各自旧基线工作。

本文件以 Python 模块级函数组织。

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L49 | `run(*args)` | 将参数转为字符串后执行外部工具，非零退出码使构建失败。 |
| L53 | `cp(*items)` | 使用当前操作系统的路径分隔符拼成 Java classpath，支持混合路径和已有 classpath 字符串。 |
| L57 | `member_digest(archive, name)` | 流式读取一个 ZIP 成员，返回 SHA-256 原始字节以供二进制比较。 |
| L62 | `tools_cp()` | 在 Android Command-line Tools 的依赖目录定位 smali/dexlib2、Guava 和 failureaccess JAR，构造 Java 编译与执行工具类路径。 |
| L70 | `compile_sources(work)` | 使用当前 KOTLIN_FILES 编译 feed.jar，然后运行 R8 生成 helper/classes.dex。保留 Feed940 的静态入口，重打包其余实现类，返回 DEX 路径。 |
| L87 | `integrate(work)` | 旧版入口按它的 CHANGED 清单提取基线 DEX，编译并运行 BuildFeed940.main 生成替换 DEX。当前 R3 的直接改写入口在 build_native.integrate。 |
| L103 | `assemble(work, helper, changed)` | 旧版归档路径重建 profile，按原条目重写 ZIP、加入 classes31.dex，再 zipalign 和签名，返回该版本的客户端产物。 |
| L124 | `verify_archive(signed, helper, changed, rules)` | 核对双方证书、对齐、成员是否齐全、是否混入加载框架条目。按旧基线逐项检查内容与压缩方式，并验证 helper 和 ZIP 完整性。 |
| L146 | `deliver(work, signed, rules, target)` | 旧版交付逻辑，将规则 APK、客户端和项目源码材料打入 release.zip。验证两包摘要、复制到新目标并核对整个归档摘要。 |
| L173 | `build(work, target)` | 独立 R2 编排器。检查旧共存基线并用早期 PowerShell 工程编译规则模块，再编 helper、改写/装配宿主、运行旧验证并输出交付包。依赖部分早期工作区文件。 |

<a id="src-nativesites-java"></a>

### NativeSites.java

[work/coexist/direct-feed-r3/NativeSites.java](work/coexist/direct-feed-r3/NativeSites.java)

当前 9.4.0 共存成品使用的宿主 DEX 改写器。由电脑端 build_native.integrate 编译并启动。

读取 base 目录中两个原 DEX，验证固定输入摘要。逐个方法按精确签名选择两种首页专用包装或共用页面包装，其他类及方法进入同一个 dexlib2 输出池。匹配数必须为 11，最终写入 new 目录。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L16 | 类 `NativeSites` | 集中维护本版额外的请求参数方法 PARAM，并在已知 9.4.0 方法表上挑选当前发布路径需要的站点。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L18 | `NativeSites.home(method, hook)` | 为两个首页专用方法生成带原签名的包装及私有原实现。响应在宿主 avoidEmptyWindow 前经过 homeResult。请求参数则在宿主 addCommonParam 完成后交给 homeParams。 |
| L44 | `NativeSites.main(args)` | 核对 classes11.dex、classes15.dex 指纹，选择 5 个首页和 6 个 Story 方法，检测重复或缺失并写出两份新 DEX。 |

<a id="src-buildfeed940-java"></a>

### BuildFeed940.java

[work/coexist/direct-feed/BuildFeed940.java](work/coexist/direct-feed/BuildFeed940.java)

共用的 dexlib2 字节码生成器。当前 NativeSites 复用这里的站点定义和页面包装。该文件自己的 main 保留早期三 DEX 的构建流程。

包装保留宿主外部签名，把原实现移到带 bilifilter940$ 前缀的私有方法，并在明确的位置添加 Feed940 静态调用。需要收尾的路径在正常返回和异常时均调用对应清理，再按原宿主行为返回或重抛。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L24 | 类 `BuildFeed940` | 定义宿主、列表、监听器、Feed940 等描述符，保存 SITES 站点映射和 INPUT 源 DEX 摘要，并提供指令生成方法。 |
| L36 | 枚举 `BuildFeed940.Site` | 共用站点枚举，含 START、HOME_BATCH、APPEND、REFRESH、HOME_VIEW、DOWN 及六种 Story 事件。R3 由 NativeSites 另选实际参与的站点。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L56 | `BuildFeed940.check(value, message)` | 条件失败时抛 IllegalStateException，让不匹配的宿主字节码在构建阶段停止处理。 |
| L59 | `BuildFeed940.words(args)` | 按 DEX 调用约定数参数占用的寄存器字数，long/double 各占 2，其余占 1。 |
| L64 | `BuildFeed940.ref(name, result, params)` | 根据方法名、返回值和参数类型生成指向 Feed940 的不可变方法引用。 |
| L67 | `BuildFeed940.call(body, method, regs)` | 检查参数字数与传入的寄存器数量，再写出短格式的静态调用指令。 |
| L72 | `BuildFeed940.observeListener(method)` | 在首页 onViewCreated 找出唯一一次原生监听器注册，替换为同宽度的包装指令，并保留原分支、异常处理和调试信息。 |
| L90 | `BuildFeed940.homeListener()` | 生成宿主中的 bilifilterListener940 辅助方法。先执行原来的列表注册，再把同一列表和监听器传给 Feed940.homeListener。 |
| L99 | `BuildFeed940.scrollOverride(owner)` | 历史路径为首页 RecyclerView 子类生成滚动回调覆盖。先报告拖动，再调用原父类，当前 NativeSites 流程跳过这项。 |
| L109 | `BuildFeed940.leave(code, site, failed)` | 在出口写入 homeLeave、storyLeave 或 storyBatchDone。对后两类写入表示宿主调用成败的布尔值。 |
| L119 | `BuildFeed940.pageMethods(method, site)` | 按站点产生原签名包装和私有原实现，保持参数连续转发。按需添加返回值替换或异常清理。首页视图还会生成监听器桥接方法。 |
| L182 | `BuildFeed940.write(input, output, seen, changed)` | 历史三 DEX 路径的一步。核对输入摘要，按旧 SITES 改写目标类，补旧首页滚动覆盖，写出当前一个 DEX。 |
| L216 | `BuildFeed940.main(args)` | 历史 CLI，依次调用 write 处理 classes11、15、21，校验完整覆盖旧的 12 个入口。当前发行构建实际运行 NativeSites.main。 |

<a id="src-updatefeedarchive-java"></a>

### UpdateFeedArchive.java

[work/coexist/direct-feed-r3/UpdateFeedArchive.java](work/coexist/direct-feed-r3/UpdateFeedArchive.java)

对完整原 APK 的工作副本增量写入替换条目，保持其余资源的布局。

build_original.build 先复制官方 APK 并准备 payload。此工具只更新传入的相对条目名，随后由调用者签名并重新检查所有未改条目的内容与偏移。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L8 | 类 `UpdateFeedArchive` | 桌面端 Zipflinger 包装类，输入是原 APK、其可写副本、payload 目录和待替换条目列表。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L9 | `UpdateFeedArchive.main(args)` | 查原 ZIP 中每项的压缩方式，删除工作副本的旧项后写入新内容。新出现的名称仅允许 classes31.dex。原本不压缩的条目仍按存储方式写入并按 4 字节对齐。 |

<a id="src-build-gradle-kts"></a>

### build.gradle.kts

[work/coexist/filter-project/app/build.gradle.kts](work/coexist/filter-project/app/build.gradle.kts)

通用 Android 规则模块的 Gradle 配置，记录应用身份、SDK 与版本号以及通用工程依赖。

当前发布脚本会读取此处的 versionName，但两个 APK 的实际编译由 Python 驱动的 Kotlin/R8 工具链执行。Gradle 文件声明的依赖与当前两个显式源码清单属于不同构建路径。

此文件通过 Gradle Kotlin DSL 配置模块，没有单独定义业务类或函数。

| 位置 | 配置块 | 实际作用 |
| --- | --- | --- |
| L1–4 | `plugins` | 声明 Android application 与 Kotlin Android 插件。 |
| L5–15 | `android / defaultConfig` | 配置 namespace、SDK 35、BuildConfig 生成、规则应用 ID、minSdk 26、targetSdk 35、versionCode 8、versionName 0.2.6。 |
| L16–19 | `compileOptions / packaging / kotlin` | Gradle 路径使用 Java/Kotlin JVM 17，并启用传统 JNI 库打包。DirectFeed 命令行 Kotlin 编译器的参数另见 `build_native.py` 和 `build.py`。 |
| L21–26 | `dependencies` | 声明 `:engine`、DexKit、仅编译使用的 Xposed API 以及单元测试 JUnit。 |

<a id="group-config"></a>

## 设置、存储与跨进程通信

规则应用写入配置，客户端在后台取得快照。状态与拦截计数沿相反方向写回。

<a id="src-settingsactivity-kt"></a>

### SettingsActivity.kt

[work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/config/SettingsActivity.kt](work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/config/SettingsActivity.kt)

规则 APK 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.config`。

规则 APK 的启动页面。用 Android 原生控件实现规则编辑、输入校验、授权、状态显示和上次退出摘要查看。

Activity 创建时读取当前规则并构建表单。用户点击保存后，先验证每批数量、Story 追加上限和正则，再由 RuleStore 保存并通知客户端。页面可见期间订阅状态变化，展示规则读取回执、累计数和进程退出信息。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L26 | 类 `SettingsActivity` | 规则应用的 Activity。持有 RuleStore、表单和状态控件、退出摘要以及分配控件 ID 的计数器。 |
| L35 | 匿名对象 `SettingsActivity.anon@35` | 状态 URI 的主线程 ContentObserver，生命周期由 Activity 管理。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L36 | `SettingsActivity.anon@35.onChange(selfChange)` | 收到状态变化时调用 updateStatus 刷新屏幕。 |
| L39 | `SettingsActivity.onCreate(savedInstanceState)` | 创建表单、加载旧设置并绑定保存和复制退出记录按钮。读取失败时显示提示并以禁用规则填表。保存时错误会定位到相应数字/正则输入框。 |
| L138 | `SettingsActivity.onStart()` | 页面进入可见状态时为指定宿主授予 URI 访问权限，注册 observer，并立即刷新状态。 |
| L145 | `SettingsActivity.onStop()` | 页面停止显示时注销 observer。 |
| L150 | `SettingsActivity.grantHostAccess()` | 给宿主授予 /config 的读取及可持久化读取权限，另授予 /changes 的读取权限。临时授权失败只记日志。 |
| L160 | `SettingsActivity.updateStatus()` | 汇总启动回执、前次退出、宿主是否读过当前配置、总拦截数。分别处理读取错误，有摘要时才显示查看退出记录按钮。 |
| L192 | `SettingsActivity.toggle(caption, checked)` | 生成带文字和初值的 Switch，分配 ID、设置最小高度并添加到表单。 |
| L200 | `SettingsActivity.number(caption, value)` | 生成有标签的单行数字 EditText，以参数值填充。 |
| L209 | `SettingsActivity.categorySwitches(scene, categories, mask)` | 按当前场景支持的类别生成开关映射，并用已有位掩码还原每个开关状态。 |
| L212 | `SettingsActivity.checkedMask(fields)` | 遍历已选分类开关，按位或合成待保存的类别掩码。 |
| L215 | `SettingsActivity.lines(caption, values)` | 为关键词、正则或 UP 主名单生成多行编辑框，把现有条目用换行连接显示。 |
| L226 | `SettingsActivity.label(caption, target)` | 在表单中增加说明文字，通过 labelFor 与目标控件 ID 关联。 |
| L234 | `SettingsActivity.entries(field)` | 从多行输入中逐行去除首尾空白、空行和重复项，保留首次出现的顺序。 |
| L237 | `SettingsActivity.dp(value)` | 按设备显示密度将 dp 换算为四舍五入后的整数像素。 |

<a id="src-rulestore-kt"></a>

### RuleStore.kt

[work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/config/RuleStore.kt](work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/config/RuleStore.kt)

客户端 `classes31.dex` 的编译输入、规则 APK 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.config`。

定义规则应用与客户端约定的 URI、消息名、JSON 格式，以及规则应用独占的 SQLite 数据库。

设置页保存修改时更新单行配置并通知 /changes。宿主第一次读到新配置时，设置页能看到已请求状态。每个计数写入方只上报一个递增的绝对值，数据库用事务和最大值处理重复投递。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L14 | Kotlin 单例 `RuleContract` | 集中定义协议常量，包括规则与宿主包名、/config、/changes、get_rules、report_total、report_startup、Bundle 键和协议版本。 |
| L32 | Kotlin 单例 `RuleCodec` | 负责把 Rules 与 JSON 互转，集中处理字段名和旧配置缺失新字段时的默认值。 |
| L70 | 类 `RuleStore` | SQLiteOpenHelper 单例，管理 bilifilter.db 版本 2，并持有用于启动状态的 RuntimeReceipts。 |
| L158 | 伴生对象 `RuleStore.Companion` | 保存 RuleStore 进程内的唯一实例。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L33 | `RuleCodec.encode(rules)` | 将总开关、两页开关、规则列表、作者匹配方式、连续追加上限、首页抓取目标和两组分类掩码写成 JSON 字符串。 |
| L47 | `RuleCodec.decode(value)` | 读取 JSON 还原 Rules。限制连续加载 1–3、首页抓取 1–100，以各场景支持掩码过滤未知位。旧配置缺少新增字段时采用相应默认值。 |
| L63 | `RuleCodec.strings(key)`（`JSONObject` 的扩展） | JSONObject 的私有扩展，将指定 JSON 数组按原顺序取为字符串列表。 |
| L74 | `RuleStore.onCreate(db)` | 创建 config 与 counters 两张表，写入 id=1 的默认规则行。 |
| L80 | `RuleStore.onUpgrade(db, oldVersion, newVersion)` | 从早于版本 2 的库升级时，为 config 增加 host_requested 并确保默认行存在。 |
| L87 | `RuleStore.insertDefaultRules(db)` | 以 INSERT OR IGNORE 写入 Rules() 的编码，避免覆盖已有配置。 |
| L91 | `RuleStore.snapshot(requestedByHost)` | 读取当前 payload。若调用来自宿主且这版配置尚无读取标记，再尝试按同一个 payload 标记并返回字符串。 |
| L102 | `RuleStore.hostRequestedRules()` | 读取 config 的 host_requested 位，供 UI 显示宿主是否请求过当前规则。 |
| L106 | `RuleStore.noteHostRequest(payload)` | 仅在 payload 尚相同且未标记时更新 host_requested，成功后通知状态 URI，可避免并发保存时记错版本。 |
| L118 | `RuleStore.save(rules)` | 编码规则，内容改变才更新数据库、清零读取标记并通知 /changes。另外尝试写旧模块的偏好镜像，镜像不可用仍以 SQLite 为准。 |
| L142 | `RuleStore.report(writer, total)` | 在事务中为 writer 建行并保存 MAX(旧总数, 新总数)，同一报告重发不会增加总数。 |
| L154 | `RuleStore.total()` | 对所有 writer 的已确认累计数求和，无记录时返回 0。 |
| L160 | `RuleStore.Companion.get(context)` | 使用 applicationContext 和带同步的惰性创建返回同一数据库帮助对象。 |

<a id="src-ruleprovider-kt"></a>

### RuleProvider.kt

[work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/config/RuleProvider.kt](work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/config/RuleProvider.kt)

规则 APK 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.config`。

规则应用导出的本机 ContentProvider，集中验证来访者的身份，并处理规则和状态 IPC。

客户端包名需属于 Binder 调用 UID，且与规则应用同签名。自身 UID 也可读配置。接口用 ContentResolver.call 传 Bundle，启动回执另要求调用方来自宿主。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L12 | 类 `RuleProvider` | Android 在规则应用进程中实例化的 Provider，按不同操作分派给 RuleStore 或 RuntimeReceipts。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L13 | `RuleProvider.onCreate()` | 返回 true，表示 Provider 就绪。数据库在实际请求时才由 RuleStore.get 获取。 |
| L15 | `RuleProvider.call(method, arg, extras)` | 校验 UID/包名/签名后分派三种操作。get_rules 返回 JSON。report_total 验证 UUID 和非负总数并回执。report_startup 以 Binder 实际 PID 接收状态。未知操作抛出异常。 |
| L48 | `RuleProvider.getType(uri)` | 返回 null，该协议未为 URI 指定 MIME 类型。 |
| L49 | `RuleProvider.query(uri, projection, selection, selectionArgs, sortOrder)` | 返回 null，规则读取使用 call 接口和 Bundle。 |
| L51 | `RuleProvider.insert(uri, values)` | 返回 null，常规 insert 不创建数据库规则。 |
| L52 | `RuleProvider.update(uri, values, selection, selectionArgs)` | 返回 0，常规 update 不提供规则写入。 |
| L54 | `RuleProvider.delete(uri, selection, selectionArgs)` | 返回 0，常规 delete 不移除规则或计数。 |

<a id="src-configclient-kt"></a>

### ConfigClient.kt

[work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/config/ConfigClient.kt](work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/config/ConfigClient.kt)

客户端 `classes31.dex` 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.config`。

客户端进程里的规则缓存和跨进程通信入口。把同步的过滤路径与后台 Provider 读写分开。

首页/Story 调用 snapshot 直接得到当前快照。单线程更新器读取规则和监听变化，另一条单线程队列持久化并重传累计拦截数。冷启动或规则暂不可读时，先返回禁用快照，让宿主继续工作。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L19 | 类 `RuleSnapshot` | 将 Rules 和针对该配置编译的一套 FilterEngine 放在同一个快照里。 |
| L24 | Kotlin 单例 `ConfigClient` | 进程级单例，拥有当前及禁用快照、更新时间、修订号、监听器、按 JSON 内容的缓存和两个串行执行器。 |
| L74 | 匿名对象 `ConfigClient.observe.anon@74` | 监听规则变动的匿名 ContentObserver，保留应用上下文供重新调度。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L21 | `RuleSnapshot.active(scene)` | 要求场景开关开启，同时有文本匹配项或非零类别掩码。Story 使用该判断决定是否有实际可用规则。 |
| L39 | `ConfigClient.snapshot(context)` | 到达复查时间就调度后台更新，同时立即返回 volatile 当前快照，调用线程不等待数据库 IPC。 |
| L44 | `ConfigClient.schedule(app, changed)` | 用 queued 合并任务，用 revision 排除加载过程中已过期的结果。规则变化先把快照置为禁用。成功后 5 秒、失败后 1 秒允许下次按需复查。 |
| L72 | `ConfigClient.observe(app)` | 为 /changes 注册观察者。注册暂时不可用时仍可通过按需定时复读取得配置。 |
| L75 | `ConfigClient.observe.anon@74.onChange(selfChange)` | 收到通知时以 changed=true 调用 schedule，令旧规则及在途旧版本失效。 |
| L85 | `ConfigClient.load(app)` | 取得 JSON 后复用相同 payload 对应的快照，内容改变才解码并新建引擎。读取或解析失败返回 null。 |
| L97 | `ConfigClient.loadPayload(app)` | 通过 get_rules 获取规则，尝试保留读取授权并触发先前计数的补传。出错时调用当前构建的 RuleFallback.read。 |
| L108 | `ConfigClient.recordBlocked(context, count)` | 只接受正的新增隐藏数，把计数同步投递给专用串行执行器。 |
| L114 | `ConfigClient.syncCount(app, delta)` | 按进程保存 writer UUID 和累计数，再经 report_total 上报绝对总数。核对对端确认值后更新已确认水位，未确认的持久化总数可在后续重试。 |
| L142 | `ConfigClient.keepGrant(context)` | 尝试取得规则 URI 的持久读取授权，成功后设置标志。授权尚不可用时保留后续尝试机会。 |

<a id="src-runtimestatus-kt"></a>

### RuntimeStatus.kt

[work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/config/RuntimeStatus.kt](work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/config/RuntimeStatus.kt)

客户端 `classes31.dex` 的编译输入、规则 APK 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.config`。

在宿主和规则应用之间传递启动、页面就绪和前一次退出摘要。

宿主把同次启动的累计状态、序号和时钟值写入 Bundle，在后台调用 report_startup。Provider 取得真实调用 PID，规则端过滤旧安装或乱序回执后保存到 SharedPreferences。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L13 | 枚举 `SceneStartup` | 页面就绪状态 PENDING、READY、FAILED，分别带有供设置界面显示的中文标签。 |
| L17 | Kotlin 数据类 `StartupReceipt` | 最近一次回执的数据模型，包含记录时间、PID、首页状态、Story 状态、整体失败标志和可空的上次退出摘要。 |
| L27 | 类 `RuntimeReport` | 宿主进程一份发送器，保存进程启动的单调时钟、进入时间、递增序号以及已知状态。 |
| L86 | 类 `RuntimeReceipts` | 规则应用的接收器，从应用安装时间和开机、PID、序号等信息判定回执是否属于当前运行。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L38 | `RuntimeReport.previousExit(summary)` | 保存并截断退出摘要到 2048 个字符，再发布新快照。 |
| L43 | `RuntimeReport.entered()` | 第一次进入目标页面时发布当前状态，即使两个页面都还未报告就绪。 |
| L45 | `RuntimeReport.scene(scene, ready)` | 根据 scene 与 ready 更新对应页面为 READY 或 FAILED，并发出新序号的快照。 |
| L54 | `RuntimeReport.failed()` | 标记整体初始化失败并发布。此方法属于通用状态接口。 |
| L59 | `RuntimeReport.publish()` | 生成带协议号、兼容版本、时钟、序号、两页状态和退出摘要的 Bundle，经后台线程调用 Provider，异常记日志。 |
| L89 | `RuntimeReceipts.updatedAt(name)` | 读取指定包的 lastUpdateTime，包不存在时返回 null。 |
| L95 | `RuntimeReceipts.record(report, callerPid)` | 检查新/旧协议、两个包的更新时间、合法 PID、启动时间与序号。同次启动只收更大序号，旧进程数据被拒绝。通过后提交偏好数据并返回提交结果。 |
| L134 | `RuntimeReceipts.last()` | 确认两个包的安装时间仍同保存值一致，再还原 StartupReceipt，安装更新后的旧记录返回 null。 |

<a id="src-nativeexit-kt"></a>

### NativeExit.kt

[work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/config/NativeExit.kt](work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/config/NativeExit.kt)

客户端 `classes31.dex` 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.config`。

在下一次打开原生首页或 Story 后，读取上次可见主进程的退出原因和可获得的栈摘要。

先用安装时间、开机编号、前台时间和 PID 选定上一次可见访问。再结合系统进程退出记录与宿主目录下的 tombstone 或 Bugly 文本。如果系统提供可读的原生栈流，还可以提取故障线程的库名和相对 PC。此路径负责诊断，不改变播放器或页面行为。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L19 | Kotlin 数据类 `VisibleRun` | 描述一次前台访问的 PID、首次显示时间、安装更新时间和开机编号。 |
| L28 | Kotlin 单例 `NativeExit` | 主进程退出诊断入口。把前台访问标记保存在 bilifilter_foreground_run，合并本地及系统证据。 |
| L73 | Kotlin 单例 `LocalNativeTrace` | 从宿主自己的文本日志提取有限的故障信息，支持标准回溯段和 Bugly NDK 文本格式。 |
| L131 | Kotlin 单例 `TombstoneFrames` | 最小化读取系统 tombstone 的 protobuf 编码，从匹配的原生或转译线程栈生成文本。 |
| L133 | Kotlin 数据类 `TombstoneFrames.Part` | 字节数组的一段半开区间，所有内层消息共享原数组、各自维护边界。 |
| L134 | Kotlin 数据类 `TombstoneFrames.Part.Field` | 一个 protobuf 字段，包括 tag、可选数值和可选的内嵌字节区间。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L20 | `VisibleRun.precedes(now, thisInstall, thisBoot)` | 只有 PID 有效、安装和开机身份一致、时间落在合理区间，才接受为上次前台访问。 |
| L23 | `VisibleRun.contains(recordPid, timestamp, now)` | 要求 PID 相同且记录时间在前台开始与本次查询之间，用以筛选系统退出记录。 |
| L30 | `NativeExit.last(context)` | Android 11 起在主进程记下本次前台访问，再查上一次匹配的退出原因与本地记录。Android 12 起对原生崩溃还会尝试系统 traceInputStream，返回供展示的摘要或 null。 |
| L79 | `LocalNativeTrace.read(reader, name, pid)` | 最多读 48 Ki 个字符，校验进程名和 PID，寻找信号及第一段栈。最多检查 12 帧，只输出匹配的库名和相对 PC。转储线程仅有次生信号时返回专门说明。 |
| L111 | `LocalNativeTrace.last(dir, name, run, now, bugly)` | 按对应命名模式和访问时间筛选日志文件，从新到旧读取。校验文件实际父目录及进程信息，命中后附上时间、PID 返回，允许文件被宿主并发清理。 |
| L135 | `TombstoneFrames.Part.fields()` | 流式枚举区间内的字段。读取 varint 与长度分隔值，跳过定长值，对越界或不支持的编码报错。 |
| L137 | `TombstoneFrames.Part.fields.number()` | 局部函数，从当前游标解析变长整数，验证输入边界和最高字节溢出。 |
| L148 | `TombstoneFrames.Part.fields.skip(n)` | 局部函数，先验证长度落在剩余字节内，再移动游标。 |
| L170 | `TombstoneFrames.Part.content(tag)` | 找到指定 tag 的首个字段并返回其内嵌区间，供读取子消息。 |
| L171 | `TombstoneFrames.Part.number(tag)` | 从指定 tag 的首个字段取数值，缺失时给 0。 |
| L172 | `TombstoneFrames.Part.string()` | 在区间长度不超过 768 字节时按 UTF-8 解码，过长则返回空字符串。 |
| L175 | `TombstoneFrames.read(input)` | 限读 8 MiB，提取崩溃 TID，从转译线程表和普通线程表搜集回溯。结果为空时返回 null，畸形 protobuf 可由上层捕获解析异常。 |
| L187 | `TombstoneFrames.read.frames(map)` | 局部函数，从所选线程表中找到 TID 对应记录，最多读取 12 帧，将通过校验的模块文件名与相对 PC 拼成输出行。 |

<a id="src-provideronly-kt"></a>

### ProviderOnly.kt

[work/coexist/direct-feed/ProviderOnly.kt](work/coexist/direct-feed/ProviderOnly.kt)

客户端 `classes31.dex` 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.config`。

为 DirectFeed 的规则读取提供最小的备用接口实现。

ConfigClient.loadPayload 调用 ContentProvider 失败时会调用这里的 read。返回空后由上层使用禁用快照，后续仍可重新从 Provider 取规则。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L4 | Kotlin 单例 `RuleFallback` | RuleFallback 单例，为 DirectFeed 的构建源码清单提供规则备用读取接口。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L5 | `RuleFallback.read()` | 返回 null。该发行方式的规则来源是独立规则应用的 Provider。 |

<a id="group-engine"></a>

## 共享规则与匹配引擎

规则的数据结构和匹配逻辑可在纯 JVM 上运行。分类信号来自下一部分的宿主模型适配。

<a id="src-filterengine-kt"></a>

### FilterEngine.kt

[work/coexist/filter-project/engine/src/main/kotlin/dev/tongyu/bilifilter/engine/FilterEngine.kt](work/coexist/filter-project/engine/src/main/kotlin/dev/tongyu/bilifilter/engine/FilterEngine.kt)

客户端 `classes31.dex` 的编译输入、规则 APK 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.engine`。

定义跨进程传输的规则模型，以及两端共享的纯 Kotlin 分类与文本匹配逻辑。

设置界面用同一个引擎验证正则。客户端每次收到新的配置快照时构造引擎并复用已编译的模式。类别判断与标题、作者匹配是不同的调用，页面适配器决定何时应用它们。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L5 | 枚举 `Scene` | 场景枚举，HOME 的 minimumAvailable 为 4、STORY 为 2。当前首页实际按原始抓取目标分页，Story 仍使用此阈值。 |
| L10 | Kotlin 数据类 `Rules` | 保存总开关、首页/Story 开关、标题关键词及正则、UP 名单、包含匹配选项、补页上限、首页原始抓取数、两个分类掩码。默认三张文本名单为空。 |
| L23 | 伴生对象 `Rules.Companion` | 保存首页每批目标的默认值 12 和最大值 100。 |
| L36 | 类 `FilterEngine` | 持有一份 Rules，把非空关键词与作者名去重，把可编译的正则缓存为 Regex，并保存无效模式。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L28 | `Rules.categories(scene)` | 按 scene 返回 homeCategories 或 storyCategories。 |
| L29 | `Rules.active(scene)` | 同时检查 enabled 和对应页面开关。该方法只表示该页面启用。 |
| L37 | `FilterEngine.blocks(scene, categories)` | 场景打开且条目类别与该场景屏蔽掩码有任一公共位时，返回 true。 |
| L44 | `FilterEngine.hasMatchers.get()`（读访问器） | 当关键词、UP 名单或已编译的有效正则中有任一项时返回 true。 |
| L46 | `FilterEngine.init`（初始化块） | 构造期间去除空白和重复正则，以忽略大小写方式逐一编译，分别收集成功和语法错误项。 |
| L61 | `FilterEngine.match(title, uploader)` | 总开关打开时依次判断标题关键词、标题正则、UP 主。标题忽略大小写，作者按原始大小写精确或包含匹配。返回带命中类型的字符串，无命中返回 null。 |

<a id="src-cardcategory-kt"></a>

### CardCategory.kt

[work/coexist/filter-project/engine/src/main/kotlin/dev/tongyu/bilifilter/engine/CardCategory.kt](work/coexist/filter-project/engine/src/main/kotlin/dev/tongyu/bilifilter/engine/CardCategory.kt)

客户端 `classes31.dex` 的编译输入、规则 APK 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.engine`。

将宿主类型名、精确展示标签和可识别的目的地 URL 转为统一的类别位。

多个信号可按位或组合后传给 FilterEngine。首页支持直播、广告、课堂及会员购，Story 支持直播、广告及充电专属。来自普通视频标题的词不参与这一层的类别识别。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L6 | 枚举 `CardCategory` | 定义五个类别位 LIVE=1、AD=2、COURSE=4、MALL=8、CHARGE=16。同一卡片可携带多个类别。 |
| L9 | 伴生对象 `CardCategory.Companion` | 持有两个场景的可选类别清单、由清单计算的掩码以及三种信号转换方法。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L15 | `CardCategory.Companion.fromType(value)` | 将宿主类型名规范为小写后查明确值。直播广告可同时返回广告与直播，未知值返回 0。 |
| L25 | `CardCategory.Companion.fromLabel(text)` | 去除标签首尾空白后匹配已知的完整中文标签，避免把一般标题中的同名词识别为分类。 |
| L34 | `CardCategory.Companion.fromLink(value)` | 用 URI 解析内部 bilibili 路由及受支持的 HTTP(S) 域名和路径。含用户信息、无法解析或不在匹配表内时返回 0。 |

<a id="src-circuitbreaker-kt"></a>

### CircuitBreaker.kt

[work/coexist/filter-project/engine/src/main/kotlin/dev/tongyu/bilifilter/engine/CircuitBreaker.kt](work/coexist/filter-project/engine/src/main/kotlin/dev/tongyu/bilifilter/engine/CircuitBreaker.kt)

客户端 `classes31.dex` 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.engine`。

限制同一浏览会话中因剩余视频不足而连续触发的自动加载。

StoryHook 按会话单独持有它。连续短缺可请求追加，达到允许次数后下次短缺会熔断，手动拖动可恢复。所有改变计数状态的方法都加了同步。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L4 | 类 `CircuitBreaker` | 内部保存 consecutiveLoads 与 tripped，供一份实时队列使用。 |
| L5 | 枚举 `CircuitBreaker.Decision` | 决策值 NONE 表示无需动作，LOAD_MORE 表示调用原生追加，TRIP 表示此次进入熔断状态。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L11 | `CircuitBreaker.afterBatch(scene, available, maxAutoLoads)` | 计数未知或已熔断时无动作。余量足够时清零连续次数，否则按 1–3 的有效上限返回追加或熔断决定。 |
| L27 | `CircuitBreaker.clearStreak()` | 仅清空连续加载次数，保留 tripped 的现状。 |
| L32 | `CircuitBreaker.manualInteraction()` | 手动交互时同时清零次数并解除熔断，开始新一轮。 |

<a id="group-host"></a>

## 原生首页与 Story 回调

从 `Feed940` 进入。首页沿请求、响应和追加动作读，Story 沿视图生命周期和视频列表读。

<a id="src-feed940-kt"></a>

### Feed940.kt

[work/coexist/direct-feed-r3/Feed940.kt](work/coexist/direct-feed-r3/Feed940.kt)

客户端 `classes31.dex` 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.hook`。

客户端原生回调的统一入口。宿主 DEX 只依赖 `Feed940` 暴露的静态方法，其内部把首页与 Story 回调送到各自的适配代码。

首次进入目标页面时取应用上下文并启动配置读取。首页请求写入 `ps`，首页响应交给 `HomeBatch` 后按原始数量记账。Story 在首次进入时装配回调表，随后沿页面创建、请求、交付、滚动和销毁事件维护会话。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L14 | 枚举 `FeedEvent` | Story 分发使用的六个事件值为 STORY_VIEW、DESTROY、PRELOADED、REQUEST、STORY_BATCH、SCROLL。 |
| L16 | 类 `Call` | 封装一次宿主回调，保存 receiver、参数数组、可覆盖的 result 及 failed 标志。 |
| L18 | 类 `HostHooks` | 以宿主 Method 对应的 FeedEvent 为键，分别持有调用前和调用后的回调表。 |
| L37 | Kotlin 单例 `Feed940` | 进程级对象，缓存应用上下文、首页过滤器、分页器、Story 回调表和运行状态报告。ThreadLocal 只保存当前正在创建的首页。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L21 | `HostHooks.before(method, callback)` | 把方法对应事件的前置回调放入 before 表。重复注册同一事件时触发检查。 |
| L22 | `HostHooks.after(method, callback)` | 注册后置回调。一个事件在 after 表中只能有一个处理器。 |
| L23 | `HostHooks.finish()` | 校验前、后回调覆盖了所有已声明的宿主事件，在装配阶段发现遗漏。 |
| L24 | `HostHooks.deliver(event, isAfter, call)` | 根据事件和前后阶段选择回调，让它修改 Call 并返回。没有回调或处理抛出 Exception 时返回 null，后者另记日志。 |
| L45 | `Feed940.mounted(view)` | 仅接受包名匹配 RuleContract.HOST 的页面上下文。首次启动异步规则读取、发进入回执，并在后台读取上次主进程退出摘要。 |
| L65 | `Feed940.homeEnter(owner, view)` | 在首页视图创建入口初始化分页器，把当前 Fragment 存到线程局部变量，让随后注册的监听器可以找到其拥有者。 |
| L77 | `Feed940.homeLeave()` | 在视图创建正常结束或异常退出时清除线程局部的首页拥有者。 |
| L78 | `Feed940.homeListener(view, callback)` | 只在当前首页创建过程中，且收到 View 和非空回调时，把宿主的列表监听器交给 RawHomePaging.bind。 |
| L84 | `Feed940.action(owner, vm, append)` | 首页追加和刷新的共用转发。owner 与 vm 齐全才通知分页器跟踪动作，异常记日志。 |
| L89 | `Feed940.homeAppend(owner, vm)` | 在宿主 LoadMoreAction 进入时，以追加标志转交本次动作和 Store 实例。 |
| L90 | `Feed940.homeRefresh(owner, vm)` | 在宿主 RefreshAction 进入时，以刷新标志转交本次动作，供分页器开启新一轮记账。 |
| L92 | `Feed940.homeParams(params)` | 首页规则开启且参数可解析为首页游标时，根据目标与剩余原始数量写回参数 ps。其他请求参数原样返回给宿主。 |
| L106 | `Feed940.homeResult(value)` | 对成功且可识别的首页响应调用 HomeBatch.filter，异步报告隐藏数，再给分页器传入原包装和原始条目数。返回原包装或过滤后的副本，解析异常保留原响应。 |
| L130 | `Feed940.installStory(ctx)` | 从 9.4.0 描述符解析出 Story 的反射方法，建立事件映射，安装 StoryHook 并核对覆盖，成功后报告 Story 就绪。 |
| L146 | `Feed940.before(event, owner, args)` | 把 receiver 和变长参数装成 Call，向 Story 的前置处理器分发。 |
| L148 | `Feed940.after(event, owner, value, failed, args)` | 把结果、失败标志和参数装成 Call，向后置处理器分发，可取回处理后的结果。 |
| L151 | `Feed940.storyEnter(owner, view)` | 首次进入 Story 时初始化上下文和回调，再发送视图创建前事件。安装或链接失败会记日志。 |
| L158 | `Feed940.storyLeave(owner, failed)` | 通知 Story 视图创建已经结束，附上宿主调用是否失败，供会话清理或安排队列检查。 |
| L159 | `Feed940.storyDestroy(owner)` | 在宿主销毁 Story 视图前发送 DESTROY，触发会话移除。 |
| L160 | `Feed940.storyPreloaded(value)` | 接收宿主 getItems 的列表，取回 PRELOADED 后置回调返回的列表。没有替代值时保留原列表。 |
| L162 | `Feed940.storyRequest(owner, first, second, kind, from, to, id, extras, token, track, options, mask)` | 按原生请求桥接方法的参数次序分发 REQUEST，供 StoryHook 判断是否为正常追加以及更新会话版本。 |
| L166 | `Feed940.storyBatch(owner, value)` | 在宿主批次交付前分发列表，取回前置处理器替换后的第一个参数交给宿主。 |
| L168 | `Feed940.storyBatchDone(owner, value, failed)` | 宿主消费列表后，连同实际交付的列表及失败标志发出后置事件，供计数和补页。 |
| L171 | `Feed940.storyScroll(owner, state)` | 转发原生分页器的滚动状态，让 Story 会话跟踪手动拖动与回到空闲。 |

<a id="src-feedmethods-kt"></a>

### FeedMethods.kt

[work/coexist/direct-feed-r3/FeedMethods.kt](work/coexist/direct-feed-r3/FeedMethods.kt)

客户端 `classes31.dex` 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.hook`。

把 DEX 方法描述符解析成客户端可以反射调用的 Java Method。

已核对的描述符来自 KnownBili940。RawHomePaging 和 Story 安装过程使用宿主自己的 ClassLoader 装载类型，并检查参数和返回类型后才保存方法。

本文件以 Kotlin 顶层函数组织。

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L7 | `typeFor(code, loader)` | 把原始类型编码映射到 Java 基本类型，把对象或数组描述符转换为类名并使用指定 ClassLoader 加载，参数 false 避免在此处初始化类。 |
| L21 | `feedMethod(descriptor, loader)` | 分离所属类、方法名、形参和返回类型，逐一解析形参并检查整段是否匹配，随后用 getDeclaredMethod 定位并核对返回类型，返回可访问的 Method。 |

<a id="src-feedpoints-kt"></a>

### FeedPoints.kt

[work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/hook/FeedPoints.kt](work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/hook/FeedPoints.kt)

客户端 `classes31.dex` 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.hook`。

为宿主适配提供带字段名的反射方法集合。

构造这些值只保存 Method 引用。当前 Feed940.installStory 实际构造 StoryPoints 给 StoryHook。当前首页直接按 KnownBili940.home 的键解析需要的方法。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L5 | Kotlin 数据类 `HomePoints` | 首页方法集合，九个字段覆盖响应边界、追加、刷新、上拉、下拉、分发、视图创建、ViewModel getter 和加载标志。 |
| L11 | Kotlin 数据类 `StoryPoints` | Story 方法集合。batch 与 request 表示批次交付及网络请求桥，currentItem、queueItem、scrollState 对应正在播放条目、按位置取条目、滚动状态。 |

两个数据类通过主构造函数保存表中列出的方法引用，文件内没有另外声明函数。

<a id="src-knownbili940-kt"></a>

### KnownBili940.kt

[work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/hook/KnownBili940.kt](work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/hook/KnownBili940.kt)

客户端 `classes31.dex` 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.hook`。

保存已核对的 9.4.0 宿主方法签名及早期共存基线的身份描述。

RawHomePaging 读取 home 表，Feed940 安装 Story 回调时读取 story 表，再经 feedMethod 转为真实 Method。当前共存构建对官方 APK 的指纹校验在 build_original.py 的输入路径中进行。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L6 | Kotlin 数据类 `ApkIdentity` | 包身份记录。包含 packageName、versionCode、size 和 sha256。 |
| L30 | Kotlin 单例 `KnownBili940` | 持有旧共存基线的 identity，以及 home 与 story 两张描述符表。表里同时有被直接接入的方法和只用于反射读取的辅助方法。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L12 | `ApkIdentity.matches(installedPackage, installedVersion, hasSplits, apk)` | 先比包名、版本、是否拆分和文件长度，条件满足再按块计算 APK 的 SHA-256，全部匹配才返回 true。 |

<a id="src-hostcardsignals-kt"></a>

### HostCardSignals.kt

[work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/hook/HostCardSignals.kt](work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/hook/HostCardSignals.kt)

客户端 `classes31.dex` 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.hook`。

从 B 站不同卡片模型上读出可以客观识别的类别，产出可按位组合的 Int。

首页从类型、目的地、展示角标及广告元数据采集信号。Story 另外读取原生直播、广告和充电状态。HomeBatch 和 StoryItems 把所得位集合传给 FilterEngine.blocks。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L10 | Kotlin 单例 `HostCardSignals` | 单例适配器。维护允许读取的 getter 名单、序列化字段对照和按类缓存，避免逐条重复扫描模型。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L21 | `HostCardSignals.fields(type)` | 沿继承链搜集实例字段，读取 Gson 的线名或实际字段名，只收录预设的展示字段。子类同名字段优先。 |
| L40 | `HostCardSignals.read(item, name)` | 优先调用匹配的零参数 getter，部分展示字段可回退到字段读取。对象为空、无匹配或反射调用失败时返回 null。 |
| L54 | `HostCardSignals.badge(value)` | 从纯字符串或标签对象的 text、labelText 提取显示文本，交给 CardCategory.fromLabel。 |
| L57 | `HostCardSignals.home(item)` | 合并首页卡片类型、URI、广告标记与角标信号。描述按钮有链接时按真实目的地识别，只有链接缺失才使用其文字。 |
| L71 | `HostCardSignals.story(item)` | 合并 Story 类型、直播及广告布尔标志、自然广告标志、付费预览和 UP 充电信息。广告直播可同时返回 LIVE 与 AD 位。 |

<a id="src-homebatch-kt"></a>

### HomeBatch.kt

[work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/hook/HomeBatch.kt](work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/hook/HomeBatch.kt)

客户端 `classes31.dex` 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.hook`。

在原生首页布局消费 Pegasus 响应之前，对成功响应的顶层卡片做类别及文本过滤。

读取卡片类型、标题、两处作者来源和类别信号。保持保留条目的原顺序。命中时只复制列表、response 和 wrapper，保留请求身份以及游标等其他属性。Feed940 使用返回值显示内容、更新计数及安排后续请求。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L12 | 类 `HomeBatch` | 缓存包装类型的 getter 和 copy 方法，并为实际遇到的卡片类型及作者对象缓存反射字段。 |
| L22 | Kotlin 数据类 `HomeBatch.Filtered` | 一次过滤有四个输出，即 wrapper、available（保留的视频卡数）、removed（隐藏条数）、raw（原列表总条数）。 |
| L24 | 类 `HomeBatch.Card` | 为一种原生卡片类型准备目的地、标题及两种作者 getter。仅在需要做视频文本匹配时解析后三项。 |
| L128 | 伴生对象 `HomeBatch.Companion` | 保存可用来做文本匹配的视频目的地集合，包括 av、vertical_av、内联视频、部分广告视频、PGC 和番剧。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L35 | `HomeBatch.filter(wrapper, engine)` | 从成功包装中取原列表。先判断类别，再对视频比较标题及作者。双作者冲突时跳过文本匹配。无命中返回原包装。有命中则复制并验证新列表。失败响应或缺失模型返回 null。 |
| L80 | `HomeBatch.uploader(value)` | 在作者对象中定位唯一带 Gson SerializedName("up_name") 的字符串字段，缓存字段并返回非空作者名。 |
| L94 | `HomeBatch.copyMethod(type, first)` | 查找返回同类型的静态 copy$default，校验首参数、待替换成分、位掩码与标记参数的位置，适应不同参数数量。 |
| L104 | `HomeBatch.copyFirst(method, original, first)` | 构造调用 copy$default 的实参，只替换第一个数据成员。使用掩码 -2 保留其他字段，为未选中的基本类型参数提供对应占位值。 |

<a id="src-rawhomepaging-kt"></a>

### RawHomePaging.kt

[work/coexist/direct-feed-r3/RawHomePaging.kt](work/coexist/direct-feed-r3/RawHomePaging.kt)

客户端 `classes31.dex` 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.hook`。

首页原始卡片数的分页控制器。把用户的一次刷新或手动追加，与该轮后续的网络响应及自动续页关联起来。

每个 ViewModel 维护一份 Page。用请求实例认领响应，用游标确定请求量，用会话版本和弱引用排除过期的延时任务。只有当前列表仍显示在前台、前次原生加载结束且本轮尚差卡片，才调用该列表的原生追加回调。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L14 | 类 `RawBudget` | 单轮计数器，保存 target、fetched、stopped。统计对象是服务器送达的原始卡片。 |
| L29 | Kotlin 数据类 `HomeCursor` | 可比较的请求游标，包含原生 idx 值 index 和拉取方向 pull。 |
| L30 | 伴生对象 `HomeCursor.Companion` | 提供从原生请求参数构造 HomeCursor 的入口。 |
| L45 | 类 `RawHomePaging` | 持有宿主反射方法、请求模型字段和以 ViewModel 为弱键的分页状态表。协调动作、响应和 UI 线程上的追加。 |
| L65 | 类 `RawHomePaging.Binding` | 一次列表绑定，弱引用列表 View 与原宿主追加回调，供延时任务核对。 |
| L69 | 类 `RawHomePaging.Page` | 一个原生页面的状态，保存 ViewModel 弱引用、binding、budget、请求对象弱引用、游标、追加标志和版本号。 |
| L102 | 匿名对象 `RawHomePaging.bind.anon@102` | 列表的 OnAttachStateChangeListener 匿名实现，捕获本次 binding 和 Page。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L16 | `RawBudget.fetched.set()`（私有写访问器） | fetched 的写权限限制在 RawBudget 内部，外部调用方只能读取累计值。 |
| L18 | `RawBudget.stopped.set()`（私有写访问器） | stopped 只能由计数器修改，避免其他组件重启已结束的批次。 |
| L19 | `RawBudget.remaining.get()`（读访问器） | 计算剩余目标。停止后为 0，否则取 target 减 fetched 与 0 的较大值。 |
| L20 | `RawBudget.receive(size)` | 已停止就忽略。空页或负数结束本轮，正数累加，累计达到或超过目标后停止。 |
| L31 | `HomeCursor.Companion.from(parameters)` | 仅接受可转为整数的 flush、可解析为 Long 的 idx 和 true/false/1/0 的 pull。任一条件不符即返回 null。 |
| L47 | `RawHomePaging.api(key)` | 以键查询 KnownBili940.home，再通过 feedMethod 解析给定类加载器中的 Method。 |
| L77 | `RawHomePaging.Page.cancel()` | 递增版本号并清空请求、游标、预算和追加标记，使旧回调失效。 |
| L87 | `RawHomePaging.bind(fragment, list, listener)` | 从列表监听器找到其真实回调，验证它属于当前 Fragment，再绑定到其 ViewModel。重复绑定复用现状，替换绑定时取消旧轮次。 |
| L103 | `RawHomePaging.bind.anon@102.onViewAttachedToWindow(view)` | 附着通知为空操作，不在视图重新附着时恢复此前批次。 |
| L104 | `RawHomePaging.bind.anon@102.onViewDetachedFromWindow(view)` | 列表脱离窗口且绑定仍为当前那一份时调用 Page.cancel。 |
| L111 | `RawHomePaging.action(owner, vm, isAppend)` | 从刷新或追加动作取出请求对象和游标，更新版本及身份。自动续页且目标相同可继承预算，用户新动作创建新预算，规则关闭时清空预算。 |
| L128 | `RawHomePaging.requestSize(default, cursor)` | 根据游标查找唯一活动请求。预算目标一致且还有余量时返回余量，否则返回调用方提供的默认目标。 |
| L134 | `RawHomePaging.busy(vm)` | 先从 Store 或 ViewModel 取原生状态，再调用该状态的加载标志方法，返回布尔值。 |
| L136 | `RawHomePaging.response(value, raw)` | 忽略缓存响应，以请求对象的引用身份与 Page 配对，一次性清理已认领的请求并累计 raw。尚有余量时把 advance 投递给列表线程。 |
| L156 | `RawHomePaging.advance(page, binding, budget, version, waits)` | 检查附着、窗口焦点、实际可见区域、配置、版本和绑定。宿主忙时每 75 ms 重查，最多延迟 30 次。空闲时调用原生追加，并为宿主未接单的情况安排清除追加标志。 |

<a id="src-storyitems-kt"></a>

### StoryItems.kt

[work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/hook/StoryItems.kt](work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/hook/StoryItems.kt)

客户端 `classes31.dex` 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.hook`。

解释 Story 的入口、视频身份和条目模型。把一个宿主列表转换为保留原顺序、可交给播放器的列表。

入口选择优先读 Fragment 参数，然后读 Intent extras 和 URI。首批没有可靠入口时，调用方可选择仅做类别过滤。类别命中优先于文本豁免。后续处理通过 AV/BV 集合统计已看视频。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L9 | Kotlin 数据类 `StoryVideoId` | 视频标识可同时持有数字 aid 和字符串 bvid，允许同一投稿在不同模型中只提供其中一个。 |
| L14 | 伴生对象 `StoryVideoId.Companion` | 保存 BV 格式规则和入口参数解析逻辑。 |
| L38 | 类 `SeenStoryVideos` | 每次会话单独保存已看的 AV 集合与 BV 集合，允许视频在不同页使用不同标识形式。 |
| L55 | 类 `StoryItems` | 缓存 StoryDetail 的身份、作者、标题、直播、图片、广告和可播放性 getter，供过滤和队列计数共用。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L10 | `StoryVideoId.known.get()`（读访问器） | 任一 ID 非空即为可识别标识。 |
| L11 | `StoryVideoId.matches(other)` | 任一侧对应的非空 AV 或 BV 相等，即视为同一条视频。 |
| L18 | `StoryVideoId.Companion.fromRoute(arguments, intent)` | 依次查 Fragment Bundle、Intent extras、分层 URI。识别 avid、aid、bvid、id 及 URI 的末段，采用第一组可用标识。 |
| L19 | `StoryVideoId.Companion.fromRoute.parse(aid, bvid, id)` | 局部解析函数。将带或不带 av 前缀的正整数解析为 aid，将符合 BV 格式的值解析为 bvid。 |
| L42 | `SeenStoryVideos.remember(id)` | 分别记下当前条目中存在的 aid、bvid。 |
| L47 | `SeenStoryVideos.alreadySeen(id)` | 两种 ID 都未命中则返回 false。任何一个命中时，把同条目里新出现的另一种标识也记下，再返回 true。 |
| L67 | `StoryItems.id(item)` | 从宿主对象取 AV/BV，将非正数 AV 和空白 BV 转为空值。 |
| L73 | `StoryItems.isVideo(item)` | 要求对象是正确类型、可播放、有已知 ID，并排除直播、普通图片、广告图片和广告直播，才算作可用视频。 |
| L79 | `StoryItems.filter(batch, engine, entry, categoriesOnly)` | 逐项先判类别，再按 categoriesOnly、可播放性、一次性的入口豁免和文本规则决定去留。单项解析异常时放行。整批无变化时返回原列表对象。 |

<a id="src-storyhook-kt"></a>

### StoryHook.kt

[work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/hook/StoryHook.kt](work/coexist/filter-project/app/src/main/java/dev/tongyu/bilifilter/hook/StoryHook.kt)

客户端 `classes31.dex` 的编译输入。Kotlin 包 `dev.tongyu.bilifilter.hook`。

管理一次竖屏 Story 浏览会话，协调预载、网络批次、入口保护、已看视频和自动加载。

安装时把处理器交给 HostHooks。进入页面读取用户点选的视频标识，交付新列表后在主线程重数剩余未看的可播放视频。销毁、进入新请求或手动滑动会改变会话状态，过期的补页任务在执行前退出。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L20 | 类 `StoryHook` | 运行在宿主内的适配器。持有 Fragment、播放器、队列和请求控制器的反射访问点，以及按页面保存的会话表和按列表身份记录的待确认计数。 |
| L21 | 类 `StoryHook.Session` | 每个页面一份。entry 记录入口视频，breaker 计连续自动加载次数，seen 保存 AV/BV，firstBatch、dragging 和 revision 区分首次交付、手动滑动和任务版本。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L60 | `StoryHook.fieldOf(type)`（`Class<*>` 的扩展） | Class 的局部扩展方法，从当前类的非静态字段中找唯一可赋给目标类型的字段，并允许后续反射读取。 |
| L64 | `StoryHook.newSession(owner)` | 从 Fragment 参数和 Activity Intent 解析入口 AV/BV。标识可用时写入 Session，否则以空入口开始。 |
| L70 | `StoryHook.activeSession(owner)` | 返回已有会话。已有视图但尚无会话时可接管已挂载页面。视图已销毁时返回 null。 |
| L78 | `StoryHook.install()` | 注册创建前后、预载 getter、销毁、请求开始、批次交付前后及滚动回调。首批保护进入时的选中视频，成功交付才确认隐藏数。用户开始拖动时重置熔断状态。 |
| L165 | `StoryHook.rememberCurrent(owner, session)` | 从当前播放器读取正在显示的条目并记住其 AV/BV，供后续剩余队列统计。 |
| L172 | `StoryHook.schedule(owner)` | 提升 revision 并在主线程稍后读取队列，给宿主时间清除 loading。验证会话、视图、加载状态和索引，只统计当前位置之后尚未看过的可播放视频，达到阈值即停止扫描。 |
| L205 | `StoryHook.refill(owner, session, remaining, rules)` | 依 CircuitBreaker 的决定保持现状、显示连续追加已达上限的提示，或把当前 Fragment 填入参数模板并调用原生静态追加请求。 |
| L221 | `StoryHook.appendTemplate()` | 校验静态请求桥的 Fragment 类型及参数布局，为两种受支持签名生成追加模板。布尔值、长整型和引用用宿主约定的默认值，末位掩码为 0xFFA。 |

<a id="group-verify"></a>

## 构建验收与诊断

JVM 样本覆盖规则行为，DEX 结构核对和 APK 检查覆盖实际构建的文件。离线栈解析工具另有独立入口。

<a id="src-verify-native-py"></a>

### verify_native.py

[work/coexist/direct-feed-r3/verify_native.py](work/coexist/direct-feed-r3/verify_native.py)

当前构建的测试入口，既运行规则与适配的 JVM 样本，也能核对签名客户端中的真实字节码。

完整构建在设定 native.CLIENT 为当前成品名后调用 verify。单独传 --fixtures 只跑 JVM 层。默认独立运行读取 build_native.CLIENT 的旧输出名，手动重跑最终共存包时应采用原 README 的“单独复验”命令。

本文件以 Python 模块级函数组织。

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L8 | `verify(work, structural=True)` | 在 checks/ 生成 android.util.Log 测试类（d 的两个重载、i、w 均返回 0），用本轮 feed.jar 编译并运行 NativeRegression。structural 为真时，再运行 VerifyFeed940 的 native 模式及 verify.dex_checks。 |

<a id="src-nativeregression-java"></a>

### NativeRegression.java

[work/coexist/direct-feed-r3/NativeRegression.java](work/coexist/direct-feed-r3/NativeRegression.java)

桌面 JVM 上运行的集成测试。用具有宿主 getter 形状的样本对象调用真实 Kotlin 代码，覆盖首页/Story 过滤、原始卡片数分页和退出信息解析。

verify_native.py 用当次构建的 feed.jar 编译并运行 main。列表复制样本还检查 Kotlin 默认参数掩码。测试分别覆盖明确的类别信号与普通标题、入口豁免与强制类别、过期进程访问与有效崩溃栈。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L10 | 类 `NativeRegression` | 测试入口和断言计数器。内部模型模拟宿主响应上的反射接口。 |
| L13 | Java record `NativeRegression.Badge` | 带 text 的角标测试 record。 |
| L14 | Java record `NativeRegression.Ad` | 广告信息样本，分别存储广告标记 marked 和广告位置标记 slot。 |
| L15 | Java record `NativeRegression.Button` | 描述按钮样本，包含按钮文字和真实跳转 URI。 |
| L16 | 类 `NativeRegression.Card` | 可配置的首页卡片，存储类型、URI、标题、推荐理由角标、广告信息及描述按钮。 |
| L24 | 类 `NativeRegression.OldStyle` | 仅通过公开字段 badge_style 暴露角标，测试老样式的反射字段回退。 |
| L25 | Java record `NativeRegression.Page` | 首页响应内层样本，保存 items、cursor、pageIndex。 |
| L31 | Java record `NativeRegression.Wrap` | 外层响应样本，封装 Page、请求身份 id、成功标志 success。 |
| L37 | Java record `NativeRegression.Owner` | Story 作者样本，保存名称。 |
| L38 | Java record `NativeRegression.Power` | Story 付费信息，提供 locked 和标签 label 两种显式信号。 |
| L39 | 类 `NativeRegression.Detail` | 可配置的 Story 视频、图片、直播和推广条目样本，按 kind 改变原生 getter 的行为。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L12 | `NativeRegression.verify(ok, what)` | 条件失败就抛 AssertionError 并指出对应断言，成功则增加 checks 计数。 |
| L13 | `NativeRegression.Badge.getText()` | 提供反射调用需要的角标文字 getter。 |
| L14 | `NativeRegression.Ad.isAd()` | 返回 marked，用于验证显式广告标记。 |
| L14 | `NativeRegression.Ad.isAdLoc()` | 返回 slot，模拟广告位标记。 |
| L15 | `NativeRegression.Button.getText()` | 返回按钮标题，测试无链接时读取标签的分支。 |
| L15 | `NativeRegression.Button.getUri()` | 返回链接，测试“文字像分类、链接到普通用户”的情况。 |
| L18 | `NativeRegression.Card.getCardGoto()` | 返回 type 作为卡片展示目的地。 |
| L18 | `NativeRegression.Card.getGoTo()` | 也返回 type，模拟宿主的另一种目的地 getter。 |
| L19 | `NativeRegression.Card.getUri()` | 返回首页卡片的跳转链接。 |
| L19 | `NativeRegression.Card.getTitle()` | 返回首页卡片的标题供关键词和正则测试。 |
| L20 | `NativeRegression.Card.getArgs()` | 固定返回 null，模拟样本缺少第一份作者信息。 |
| L20 | `NativeRegression.Card.getUpArgs()` | 固定返回 null，模拟样本缺少备用作者信息。 |
| L21 | `NativeRegression.Card.getRcmdReasonStyle()` | 返回样本的推荐理由角标。 |
| L21 | `NativeRegression.Card.getAdInfo()` | 返回附在卡片上的广告元数据。 |
| L22 | `NativeRegression.Card.getDescButton()` | 返回描述按钮，供标签和目的地优先级测试。 |
| L26 | `NativeRegression.Page.getItems()` | 返回样本列表供 HomeBatch 读取。 |
| L27 | `NativeRegression.Page.copy$default(p, items, cursor, index, mask, unused)` | 模拟 Kotlin copy$default。检查 mask 为 -2，替换条目列表并保留原 cursor 和 pageIndex。 |
| L32 | `NativeRegression.Wrap.getResponse()` | 返回内层 Page。 |
| L32 | `NativeRegression.Wrap.getSuccess()` | 返回请求成功标志，支持测试失败响应。 |
| L32 | `NativeRegression.Wrap.getRequestPram()` | 返回请求对象 id，模拟宿主实际拼写 getRequestPram。 |
| L33 | `NativeRegression.Wrap.copy$default(p, page, id, success, mask, unused)` | 模拟外层默认参数复制，检查掩码并只替换 Page，保留请求身份和成功状态。 |
| L37 | `NativeRegression.Owner.getName()` | 返回作者名供文本匹配。 |
| L38 | `NativeRegression.Power.getShowPaywall()` | 返回是否展示付费墙。 |
| L38 | `NativeRegression.Power.getSpaceArchiveBadge()` | 返回可用于识别充电专属的角标。 |
| L41 | `NativeRegression.Detail.<init>(id, kind)`（构造函数） | 显式构造器，保存测试条目 ID 与类型，其他字段可由测试另行设置。 |
| L42 | `NativeRegression.Detail.getAid()` | 将数字 ID 作为 AV 标识返回。 |
| L42 | `NativeRegression.Detail.getBvid()` | 为同一数字 ID 构造测试 BV 字符串。 |
| L42 | `NativeRegression.Detail.getTitle()` | 返回可配置的竖屏标题。 |
| L43 | `NativeRegression.Detail.getOwner()` | 返回名为“普通作者”的作者样本。 |
| L44 | `NativeRegression.Detail.isLive()` | 只有 live 样本返回真。 |
| L44 | `NativeRegression.Detail.isAdLive()` | 只有 ad-live 样本返回真，组合测试广告与直播两种信号。 |
| L45 | `NativeRegression.Detail.isAdImage()` | 识别 ad-image 样本。 |
| L45 | `NativeRegression.Detail.isImage()` | 识别普通 photo 样本。 |
| L46 | `NativeRegression.Detail.isPlayableVideo()` | 返回当前样本是否为非普通图片，其他排除项由生产适配器进一步检查。 |
| L46 | `NativeRegression.Detail.isAd()` | 识别普通 ad 标记样本。 |
| L47 | `NativeRegression.Detail.getGotoIsAd()` | 模拟 goto-ad 目的地广告标志。 |
| L47 | `NativeRegression.Detail.isNaturalAd()` | 模拟 natural-ad 原生广告标志。 |
| L48 | `NativeRegression.Detail.isChargePreviewVideo()` | 模拟 charge 付费预览标志。 |
| L48 | `NativeRegression.Detail.getUpowerInfo()` | 返回附在样本上的充电元数据对象。 |
| L50 | `NativeRegression.rules(enabled, home, story, homeMask, storyMask, request)` | 按总开关、两个页面开关、类别掩码和首页目标构造测试用 FilterEngine。 |
| L53 | `NativeRegression.feeds()` | 直接运行首页和 Story 样本，涵盖单项类别、误判、全部隐藏、无效响应、文本规则与入口优先级，以及分页目标、游标和已看 AV/BV 集合。 |
| L128 | `NativeRegression.varint(v)` | 将整数编码为 protobuf varint 字节，用于拼装测试流。 |
| L129 | `NativeRegression.cat(parts)` | 连接多段原始字节生成完整测试消息。 |
| L130 | `NativeRegression.n(tag, v)` | 组合字段号和整数值，构造 wire type 0 的测试字段。 |
| L131 | `NativeRegression.part(tag, data)` | 组合字段号、长度和内容，构造 wire type 2 的嵌套字段。 |
| L132 | `NativeRegression.string(tag, s)` | 使用 UTF-8 将文本封装成长度分隔的测试字段。 |
| L133 | `NativeRegression.exits()` | 验证 PID/时间/安装与开机筛选、两种文本栈格式、次生转储线程、限制读取范围、protobuf 线程和畸形输入。 |
| L171 | `NativeRegression.main(args)` | 运行 feeds 与 exits，输出成功断言的总数。 |

<a id="src-verifyfeed940-java"></a>

### VerifyFeed940.java

[work/coexist/direct-feed/VerifyFeed940.java](work/coexist/direct-feed/VerifyFeed940.java)

在电脑端验证宿主字节码结构。对照真实的原始和修改后 DEX，检查宿主原实现、包装调用次序和过滤入口能否逐一对应。

R3 传入 native 模式。验证器在内存中撤回已知包装，使用规范化的 Smali 对照两边的类，再从 helper 的 DEX 枚举实际暴露入口，核对宿主调用所用的方法描述符。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L22 | 类 `VerifyFeed940` | 管理预期回调表、已访问站点及被调用的过滤入口集合，并记录监听器桥接等结构是否出现。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L42 | `VerifyFeed940.require(b, what)` | 断言辅助方法，条件不符即抛 AssertionError 并提供原因。 |
| L43 | `VerifyFeed940.read(path)` | 打开并缓冲读取指定 DEX，交给 dexlib2 解析为 DexBackedDexFile。 |
| L48 | `VerifyFeed940.render(c)` | 以顺序标签和调试信息输出类的 Smali，去掉空行并规范化等同于 VM 默认的静态字段写法，便于有意义的文本对照。 |
| L77 | `VerifyFeed940.calls(m)` | 按指令顺序提取方法体中的 MethodReference，用于检查监听器注册及其他包装的调用顺序。 |
| L83 | `VerifyFeed940.recover(c)` | 找出私有原实现和对应包装，核对转发次数、寄存器、回调次序、异常清理和监听器桥。还原原方法到内存 ClassDef，供随后与底包比较。 |
| L156 | `VerifyFeed940.main(args)` | 选择当前两 DEX 或历史三 DEX 模式，逐类执行还原比较。再扫描 helper 命名空间、native 标志及公开静态入口，验证其与宿主已连接描述符集合一致。 |

<a id="src-verify-py"></a>

### verify.py

[work/coexist/direct-feed/verify.py](work/coexist/direct-feed/verify.py)

提供历史的 JVM/宿主审计命令，并为当前 R3 提供最终 APK 中 helper 的链接和字节检查。

R3 通过 verify_native 调用其中的 dex_checks，输入是相同阶段目录下的签名 APK、new/ 和 helper/。直接作为脚本运行时还会调用旧测试入口。

本文件以 Python 模块级函数组织。

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L12 | `runtime_tests(work)` | 旧回归流程，生成 android.util.Log 测试替身（两个 d 重载和 w），编译并运行旧工作区里的 FeedRegression.java。 |
| L26 | `audit_host(work)` | 编译 VerifyFeed940 并按历史默认模式检查三份 DEX。 |
| L34 | `dex_checks(work)` | 比较 APK 内两个修改 DEX 和 helper 的真实字节。用 Dex 解析所有宿主 DEX，核对 helper 命名空间、无同名宿主类、无旧加载框架类型引用，以及外部类型能在平台类或允许的注解命名空间中找到。 |

<a id="src-dexinspect-py"></a>

### dexinspect.py

[work/coexist/filter-project/work/dexinspect.py](work/coexist/filter-project/work/dexinspect.py)

供开发和验收脚本只读检查 APK 中的 Dalvik 字节码。它给出类描述符、字段、方法签名和指令引用，是核对 9.4.0 宿主接入点的基础工具。

作为模块使用时，从一个 DEX 的字节建立索引，再按类遍历成员和指令。作为命令行工具使用时，只扫描 APK 里匹配名称的 DEX，将正则命中的结果打印出来。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L4 | 类 `Dex` | DEX 字节读取器。保存原始字节及字符串、类型、方法原型、字段、方法和类定义表，后续解析共用这些索引。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L5 | `Dex.__init__(self, b)` | 读取 DEX 头中的各表偏移与数量，解码字符串，并把字段和方法索引整理为可比较的描述符。 |
| L19 | `Dex.tlist(self, p)` | 从给定偏移解析参数或接口的类型索引列表。偏移为零时返回空列表。 |
| L21 | `Dex.u(self, p)` | 按小端序从指定位置读取一个 32 位无符号整数，供头字段和偏移解析使用。 |
| L22 | `Dex.leb(self, p)` | 解码一个无符号 LEB128 变长整数，返回数值及下一个字节位置。 |
| L28 | `Dex.defs(self)` | 遍历 class_def 和压缩的 class_data，展开差分成员索引，产出类、父类、接口、源文件、字段、方法代码偏移及注解偏移。 |
| L41 | `Dex.ops(self, off)` | 按指令宽度遍历方法代码，跳过内嵌数据块，产出代码单元位置、操作码及可解出的字符串、类型、字段或方法引用。 |
| L63 | `main()` | 读取 APK 路径、模式、正则及可选 DEX 名单。`str` 查字符串，`class` 查类和成员，`ops` 列指令，`xref` 先筛候选再解码确认引用。 |

<a id="src-checksavednativetrace-java"></a>

### CheckSavedNativeTrace.java

[work/direct-native/qa/CheckSavedNativeTrace.java](work/direct-native/qa/CheckSavedNativeTrace.java)

用于离线核对原生退出摘要解析的 JVM 小程序。它复用手机端 `LocalNativeTrace.read`，可以用已经保存的文本验证某个 PID 的提取结果。

命令行依次接收 UTF-8 文本路径、PID 和期待出现的片段。这个入口需要单独执行，位于 QA 目录，随手机交付的两个 APK 均不包含它。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L7 | 类 `CheckSavedNativeTrace` | 独立 QA 入口类，用本地保存的诊断文本验证共存客户端的原生退出摘要提取器。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L8 | `CheckSavedNativeTrace.main(args)` | 以 UTF-8 打开文件，将共存客户端包名和指定 PID 交给 LocalNativeTrace.read。检查结果含预期字符串，成功时只打印 PID 及结果开头两行。 |

<a id="group-history"></a>

## 历史对照实验与仍在使用的工具

R1、R2 的独立构建以旧产物为输入。当前版本继续引用 `signing` 和 `add_channel` 等小范围功能。

<a id="src-build-r1-original-id-trial-py"></a>

### build_r1_original_id_trial.py

[work/identity-qa/build_r1_original_id_trial.py](work/identity-qa/build_r1_original_id_trial.py)

历史 R1 原包名对照实验的构建器。当前主脚本只在选择原包名变体时借用 `add_rules_query`。正式共存入口走 `clone_manifest`。

独立执行会读取旧版固定输入，生成原包名客户端和配套设置包并对比身份、可见性和载荷。理解现版共存客户端时，可直接从 build_original.py 进入。

本文件以 Python 模块级函数组织。

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L25 | `add_rules_query(blob)` | 在二进制清单的 queries 节点中定位唯一的官方包声明，复制对应元素并替换成规则包名，重建字符串池和总长度，保留其他节点。 |
| L54 | `assemble(reference, overrides, workspace, filename)` | 复制参考 APK 的成员，去除旧版三个 JAR 签名条目，写入指定替换内容，再对齐并用项目签名生成候选 APK。 |
| L72 | `identity_sources(workspace, stock)` | 从历史发布归档提取匹配的源码到临时目录，核对预期标识，调整原包名实验的宿主合同与身份信息，再载入该快照的构建模块。 |
| L113 | `compile_rules(project, release, work)` | 编译历史 0.2.2 规则模块及其旧依赖，将资源与代码整理为 classes.dex、AndroidManifest.xml 和 resources.arsc 三段数据供 assemble 使用。 |
| L144 | `build(stock)` | 校验固定的历史输入，构建辅助代码和规则，运行旧版检查，生成并签署两份试验 APK，复核渠道、载荷、包可见性及路由声明后输出到 QA 目录。 |
| L172 | `build.description(apk)` | build 内部的局部函数。把一个 APK 的清单映射为标签、父标签及属性的列表，便于成对比对。 |

<a id="src-build-r1-resource-trial-py"></a>

### build_r1_resource_trial.py

[work/identity-qa/build_r1_resource_trial.py](work/identity-qa/build_r1_resource_trial.py)

历史 R1 资源包名对照实验。现版构建仍借用 `add_channel` 复写固定版本的公开渠道字段。独立的资源表替换仅用于旧实验。

旧入口核对输入、在副本内原位替换同长度资源表、签名并核验所有 ZIP 载荷与偏移。现版主流程可单独调用这里的渠道处理，无须启动这一实验。

本文件以 Python 模块级函数组织。

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L24 | `run(*args)` | 将参数转成命令行字符串并启动子进程。非零退出码会中止本次构建。 |
| L28 | `sign(source, destination)` | 用项目测试证书签署输入 APK，生成保留对齐的 v1、v2、v3 签名输出。 |
| L35 | `add_channel(stock, apk, work)` | 使用 JDK 编译 MatchDownloadChannel.java，配上 Walle 与 JSON 依赖，运行它将固定官方样本的公开渠道字段写入项目 APK。 |
| L42 | `change_resource_table(archive, replacement)` | 就地替换未压缩且长度相同的 resources.arsc，检查本地文件头与中央目录，再更新两份 CRC。布局不符时拒绝处理。 |
| L78 | `verify_payloads(original, candidate, expected, same_offsets=False)` | 核对除旧 JAR 签名条目外的成员集合，逐项比较指定替换的字节及其他成员的 SHA-256。可选检查偏移、压缩方式，返回检查的成员数。 |
| L100 | `verify_signed(apk)` | 要求项目证书及指定的 v1、v2、v3 签名方案均通过，并运行 zipalign 检查对齐。 |
| L106 | `resource_trial(stock)` | 以固定 R1 与官方包做对照，先验证两份资源表仅包名不同，再在一次性副本中恢复官方表，签名、写渠道并验证载荷与偏移后保存试验 APK。 |

<a id="src-build-channel-trial-py"></a>

### build_channel_trial.py

[work/identity-qa/channel-tool/build_channel_trial.py](work/identity-qa/channel-tool/build_channel_trial.py)

历史 R2 下载渠道对照实验，同时为现版构建提供独立的签名校验函数 `signing`。此脚本自身的 CLI 会生成两个实验样本。

独立运行时分别以固定官方包和 R2 构造对照样本，核对写入公开渠道前后的签名、ZIP 对齐、归档布局和每个成员的内容。

本文件以 Python 模块级函数组织。

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L28 | `signing(apk, expected_cert)` | 执行 apksigner 验证预期证书与 v2/v3。若归档声明 JAR 签名，再按 Android 23 条件独立核验 v1，最后返回通过的签名方案集合。 |
| L53 | `check_members(reference, test)` | 逐项比较两个 APK 的成员顺序、重复项、时间、CRC、尺寸、压缩方式和偏移，并比对解压后的 SHA-256。 |
| L68 | `build(stock, r2, walle_classes, json_jar, destination)` | 校验固定官方包及 R2 的摘要和签名，确认目标文件名可用，在临时目录构造两份对照样本、登记渠道、检查签名和成员，全部通过后转入输出目录。 |

<a id="src-matchdownloadchannel-java"></a>

### MatchDownloadChannel.java

[work/identity-qa/channel-tool/MatchDownloadChannel.java](work/identity-qa/channel-tool/MatchDownloadChannel.java)

电脑端的 Walle 渠道元数据工具。它处理官方样本已经公开的下载渠道字段，当前打包入口与历史渠道实验都能调用它。

读取已核验官方样本和项目签名的本地客户端副本，要求源值与固定版本一致且目标初始无渠道，然后写入并读回比较。

| 源码行 | 定义的类型 | 主要作用与状态 |
| --- | --- | --- |
| L7 | 类 `MatchDownloadChannel` | 单入口命令行类，通过 Walle 的 ChannelReader 和 ChannelWriter 读写发行渠道元数据。 |

| 源码行 | 函数、方法或访问器 | 程序做了什么 |
| --- | --- | --- |
| L8 | `MatchDownloadChannel.main(args)` | 接受源 APK、目标 APK 两个路径。源映射必须只有 channel=html5_share_source_qqchat。检查目标无现有值，写入后比较整个映射并输出结果。 |
