# BiliFilter DirectFeed

免 Root、支持与官方客户端共存的哔哩哔哩（9.4.0）内容过滤工具。

BiliFilter DirectFeed 直接在 B 站原生「首页推荐」和「竖屏 Story」的数据入口处执行过滤，无需 Root 权限，也无需安装 LSPosed 等框架。使用时会安装两个配套应用：B站过滤规则（共存）负责管理规则与查看拦截状态，**B站过滤测试**是你日常登录、刷推荐和看视频的原生客户端。

- **适用宿主版本**：哔哩哔哩官方 `9.4.0`（`versionCode 9040200`，单 APK，渠道 `html5_share_source_qqchat`）
- **规则应用版本**：`0.2.6`（`versionCode 8`，最低支持 Android 8.0 / API 26）
- **运行方式**：免 Root、独立包名共存、本机 ContentProvider 同签名通信
- **开源协议**：MIT

## 核心特性

- **免 Root 共存运行**：客户端使用独立包名（`dev.tongyu.bilifilter.client`），隔离自定义权限、Provider 与外部唤起路由，可与手机里原有的官方 B 站同时安装、互不干扰。
- **首页推荐过滤**：支持按分类屏蔽（直播、广告、课堂、会员购），并支持标题关键词、正则表达式与 UP 主名单过滤。
- **竖屏 Story 过滤与入口保护**：支持按分类屏蔽（直播、广告、充电专属）及标题/UP 主文本过滤；同时对用户主动点选进入的首条视频提供文本规则豁免，防止误拦截想看的视频（显式分类开关仍正常生效）。
- **智能补页与防死循环**：
  - 首页按服务器返回的**原始卡片数**进行单轮统计与自动续页（默认每轮 12 张，可设 `1–100`），离开首页或切到其他页面后自动停止追加。
  - Story 在剩余未看可播放视频少于 2 条时自动尝试追加，默认连续追加上限为 3 次（可设 `1–3`），达到上限后自动熔断，手动滑动即可恢复。
- **独立规则管理与运行诊断**：规则应用无网络权限声明，仅在本机 SQLite 中保存配置，并通过同签名校验向客户端下发规则；界面实时显示规则同步回执、累计拦截数以及上次进程退出诊断摘要。

## 快速上手

### 1. 安装两个应用

三个 APK 可从 [v9.4.0 Release](https://github.com/inicci/BiliFilter-DirectFeed-9.4.0/releases/tag/v9.4.0) 下载。使用过滤功能只需安装下列两个配套应用；`00-Bilibili-Official-9.4.0.apk` 是可选的官方原版底包。完整配套功能需要 Android 8.0 及以上的 ARM64 设备。

请确保你获取的两个 APK 来自同一套发布包（或由同一签名密钥自行编译）：

1. 先安装规则应用：`01-BiliFilter-Rules-0.2.6.apk`（桌面图标名称：**B站过滤规则（共存）**）。
2. 再安装共存客户端：`02-BiliFilter-DirectFeed-9.4.0-Coexist.apk`（桌面图标名称：**B站过滤测试**）。

如果你习惯使用 ADB 安装：

```powershell
adb install -r .\01-BiliFilter-Rules-0.2.6.apk
adb install -r .\02-BiliFilter-DirectFeed-9.4.0-Coexist.apk
```

### 2. 配置过滤规则

1. 打开 **B站过滤规则（共存）**。
2. 开启「启用过滤」，并按需开启「首页推荐」或「竖屏 Story」开关。
3. 勾选需要屏蔽的内容分类，或填写标题关键词、正则表达式、UP 主名单（每行一条）。
4. 点击「保存规则」。

> 默认配置下，标题关键词、正则表达式和 UP 主名单为空，两个页面各自支持的分类屏蔽默认勾选。标题关键词与正则均忽略大小写；UP 主名单区分大小写，默认精确匹配，可在设置中切换为包含匹配。

### 3. 确认规则生效

1. 打开 **B站过滤测试**，登录账号并刷新首页或进入竖屏视频流。
2. 切回 **B站过滤规则（共存）** 查看状态区域：
   - 看到「B 站已通过规则接口请求当前配置」，说明客户端已成功读取最新规则。
   - 当推荐流中实际命中并隐藏卡片后，累计拦截数会自动增加。

### 过滤能力一览

| 功能项 | 首页推荐 | 竖屏 Story |
| --- | --- | --- |
| 分类屏蔽 | 直播、广告、课堂、会员购 | 直播、广告、充电专属 |
| 标题与 UP 主匹配 | 针对可识别的视频卡片生效；两处作者字段冲突时自动跳过文本匹配 | 针对可播放视频生效；首条主动点选进入的视频豁免文本规则 |
| 自动补页策略 | 按服务器返回的原始卡片数累计，默认 12 张，可设 `1–100` | 剩余未看可播放视频少于 2 条时补页，连续最多 3 次（可设 `1–3`） |
| 保留原有体验 | 命中时保持原有卡片顺序与请求属性 | 按 AV/BV 记录已看视频，手动滑动重置连续追加计数 |

**关于首页补页数量的说明**：假设你将首页目标设为 `25`，某次刷新服务器返回 10 张卡片且其中 2 张被过滤，那么界面会展示保留的 8 张，但补页计数器会按原始数量记为 `10 / 25`（还差 15 张）。只要你仍停留在首页且当前加载结束，客户端会自动触发下一批拉取；若每批固定返回 10 张，本轮会在累计达到 30 张原始卡片后结束。

## 工作原理

两个应用运行在各自独立的进程中，通过 Android 原生 ContentProvider 通信。规则应用严格校验调用方的包名与签名证书，只有同签名的共存客户端才能读取规则并上报统计。

```mermaid
flowchart TD
  A["B站过滤规则（共存）"] --> B["RuleStore (SQLite)"]
  B -->|"RuleProvider 同签名通信"| C["ConfigClient (客户端规则快照)"]
  D["B 站原生首页 / Story 回调"] --> E["Feed940 统一入口"]
  C --> E
  E --> F["HomeBatch / RawHomePaging"]
  E --> G["StoryHook / StoryItems"]
  F --> H["原生首页推荐流"]
  G --> I["原生竖屏播放队列"]
```

在客户端侧，项目仅在官方 9.4.0 底包的基础上修改了 `AndroidManifest.xml`、`classes11.dex`（5 个首页方法）、`classes15.dex`（6 个 Story 方法）以及 ART 启动配置（`baseline.prof` / `baseline.profm`），并新增包含过滤逻辑的 `classes31.dex`。原版资源文件（`resources.arsc`）和全部 83 个原生 `.so` 库均保持不变；直播间、普通动态列表与搜索页仍沿用官方逻辑。

## 常见问题

**会覆盖或影响手机里原本安装的官方 B 站吗？**
不会。共存版使用独立包名（`dev.tongyu.bilifilter.client`），可以与官方客户端同时安装，数据相互独立。

**为什么保存规则后，累计拦截数一直是 0？**
请先打开「B站过滤测试」实际刷新首页或滑动 Story，再回到规则应用检查是否显示「已请求当前配置」。只有在规则成功同步且推荐流里确实命中过滤条件时，计数才会增长。如需进一步排查，可连接 ADB 运行 `adb logcat -s BiliFilter` 观察 `raw` 与 `hidden` 日志。

**覆盖安装时提示 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` 怎么办？**
Android 要求覆盖安装的新旧版本必须使用同一签名，且规则应用与客户端之间也必须同签名。如果你从官方发布版切换为自己编译的自签版本，请先卸载旧版，再成对安装新签名的两个 APK。

**支持更新版本的 B 站客户端吗？**
当前源码仅适配并校验官方 `9.4.0` 单 APK（`versionCode 9040200`）。由于不同版本的混淆方法名与数据结构会发生变化，升级宿主版本需要重新核对方法描述符、字节码接入点并更新回归测试。

**下载的发布包如何核对完整性？**
以下为已发布交付文件的 SHA-256 校验值（如果你使用个人密钥自行构建，成品指纹会随签名变化，请以构建校验输出为准）：

| 文件名 | SHA-256 |
| --- | --- |
| `01-BiliFilter-Rules-0.2.6.apk` | `a367da93cf28af59ef5a3d21801a4fa3e646cd2efe57e75658724e16d65f4ac9` |
| `02-BiliFilter-DirectFeed-9.4.0-Coexist.apk` | `34f4cea3d5a7efee9a0f69c2b0dcce7c39d054818dc0725ab76bec204378d6da` |
| `DirectFeed-Plugin-Source.zip` | `11f6e8b1b70a29de16542342d4b910f25a039e990db82b258395695cd64e04c9` |

## 从源码构建

面向希望自行编译、修改规则或二次开发的开发者。本仓库通过 Python 脚本编排命令行 Kotlin 编译器、R8 与 Android SDK 完成双包构建（仓库内不含 Gradle Wrapper）。

> 建议将源码解压至可写的**短英文路径**（例如 `C:\src\directfeed`），避免 Windows 下部分版本 `aapt.exe` 因中文路径报错。完整构建的中间目录约占用 704 MiB 空间。

### 1. 准备环境与工具

| 工具 | 要求 / 验证配置 | 用途 |
| --- | --- | --- |
| Python | 3.11+（已验证 3.14.3） | 驱动构建脚本与文件校验 |
| JDK | OpenJDK 21（Java 工具以 `--release 17` 编译） | `java`、`javac`、`keytool` |
| Android SDK Platform | Android 35（含 `android.jar`） | 编译 Kotlin 与资源链接 |
| Android SDK Build Tools | 36.0.0 | `aapt`、`aapt2`、`zipalign`、`d8/R8`、`apksigner` |
| Android SDK Command-line Tools | 19.0（位于 `cmdline-tools/latest`） | `profgen`、`zipflinger`、`dexlib2`、`Guava` |
| Kotlin/JVM 编译器 | 已验证 `2.4.0-release-281` | 编译规则与过滤逻辑 |

在 Windows PowerShell 中配置当前会话环境变量：

```powershell
Set-Location C:\src\directfeed
$jdkRoot = 'C:\Java\jdk-21'
$env:BILIFILTER_SDK = 'C:\Android\Sdk'
$env:BILIFILTER_KOTLIN = 'C:\Tools\kotlinc'
$stock = 'C:\inputs\iBiliPlayer-html5_share_source_qqchat.apk'
$stage = Join-Path $PWD 'out\coexist'
```

同时打开 `work/coexist/validate_pair.py`，将文件中的 `JDK` 和 `BUILD_TOOLS` 常量修改为你本机的实际路径：

```python
JDK = Path(r"C:\Java\jdk-21")
BUILD_TOOLS = Path(r"C:\Android\Sdk\build-tools\36.0.0")
```

### 2. 准备官方底包与清单样本

准备哔哩哔哩官方 `9.4.0` 单 APK，并核对其完整性：

- **文件大小**：`201755139` 字节
- **APK SHA-256**：`77164d8869e613d5838e93e1f246ad3e9e668cb7d1196aaa6cf67fdd780ee6d1`
- **官方签名证书 SHA-256**：`93ba270f5521139ecafe4bb638ac5b1198bc548f62d9fd8f8580a079faf5910e`

构建脚本还需要 `work/coexist/client-base.apk` 作为 Manifest 对照样本。以下两种方式任选其一：

- **方式 A（仅手头有官方底包时推荐）**：直接用脚本生成基线样本。

```powershell
python .\work\coexist\prepare_client.py $stock .\work\coexist\client-base.apk
```

- **方式 B（已有已发布的共存客户端时）**：从中提取 `AndroidManifest.xml` 作为独立对照。

```powershell
$publishedClient = 'C:\inputs\02-BiliFilter-DirectFeed-9.4.0-Coexist.apk'
@'
import sys
from zipfile import ZipFile

with ZipFile(sys.argv[1]) as source, ZipFile(sys.argv[2], "x") as reference:
    reference.writestr("AndroidManifest.xml", source.read("AndroidManifest.xml"))
'@ | python - $publishedClient .\work\coexist\client-base.apk
```

### 3. 准备电脑端渠道依赖（Walle 与 org.json）

打包阶段需要读写并复核原包的公开下载渠道字段，请准备以下两个桌面端依赖（[Walle 对应提交](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FMeituan-Dianping%2Fwalle%2Ftree%2Ff78edcf1117a0aa858a3d04bb24d86bf9ad51bb2) · [org.json 发布页](https://www.google.com/search?q=https%3A%2F%2Fcentral.sonatype.com%2Fartifact%2Forg.json%2Fjson%2F20240303)）：

```powershell
$jsonJar = Join-Path $PWD 'work\direct-r2\org-json.jar'
$walleClasses = Join-Path $PWD 'work\identity-qa\channel-tool\classes'
$walleRepo = Join-Path $PWD 'out\deps\walle'
New-Item -ItemType Directory -Force -Path (Split-Path $jsonJar), $walleClasses, (Split-Path $walleRepo) | Out-Null

if (-not (Test-Path -LiteralPath $jsonJar)) {
    Invoke-WebRequest -UseBasicParsing -Uri 'https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar' -OutFile $jsonJar
}
git clone https://github.com/Meituan-Dianping/walle.git $walleRepo
git -C $walleRepo checkout --detach f78edcf1117a0aa858a3d04bb24d86bf9ad51bb2
$sourceDirs = @("$walleRepo\payload_reader\src\main\java", "$walleRepo\payload_writer\src\main\java")
$walleSources = @(Get-ChildItem -LiteralPath $sourceDirs -Recurse -Filter '*.java' -File | ForEach-Object FullName)
& "$jdkRoot\bin\javac.exe" --release 11 -encoding UTF-8 -cp $jsonJar -d $walleClasses @walleSources
```

### 4. 生成本地签名密钥

发布版私钥不随源码分发。首次在本地构建时，可生成一套开发签名密钥，并将输出的 64 位小写 SHA-256 证书指纹填入 `work/coexist/validate_pair.py` 中的 `CERT` 常量（保留其中的 `VERIFIED_SHA256` 与 `STOCK_CERT` 原值不动）：

```powershell
$keyDir = Join-Path $PWD 'work\coexist\filter-project\work\sdk-build'
New-Item -ItemType Directory -Force -Path $keyDir | Out-Null
$keyFile = Join-Path $keyDir 'debug.keystore'
& "$jdkRoot\bin\keytool.exe" -genkeypair -keystore $keyFile -storetype JKS -alias androiddebugkey -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 3650 -dname 'CN=DirectFeed Local'
$certFile = Join-Path $keyDir 'local-signing.cer'
& "$jdkRoot\bin\keytool.exe" -exportcert -keystore $keyFile -storepass android -alias androiddebugkey -file $certFile
(Get-FileHash -Algorithm SHA256 -LiteralPath $certFile).Hash.ToLowerInvariant()
```

### 5. 执行构建与回归测试

运行完整共存构建（自动完成编译、DEX 改写、ART 启动配置重建、签名、布局检查及 82 项 JVM 回归测试）：

```powershell
python -u .\work\coexist\direct-feed-r3\build_original.py $stock $stage --coexist
```

构建完成后，最终产物位于 `$stage` 目录中：

- `$stage\01-BiliFilter-Rules-0.2.6-Native.apk`（规则应用，交付命名 `01-BiliFilter-Rules-0.2.6.apk`）
- `$stage\DirectFeed-9.4.0-Coexist-Layout-QA.apk`（共存客户端，交付命名 `02-BiliFilter-DirectFeed-9.4.0-Coexist.apk`）

常用开发辅助命令：

```powershell
# 仅重新编译规则应用（仅修改设置界面时可用）
python .\work\coexist\direct-feed-r3\build_native.py .\out\settings-only settings

# 单独重跑 JVM 规则与适配回归测试（读取 $stage\feed.jar）
python .\work\coexist\direct-feed-r3\verify_native.py $stage --fixtures
```

## 项目结构

源码根目录下的 `work/` 目录包含全部可编辑代码与构建工具：

| 目录 | 说明 |
| --- | --- |
| `work/coexist/direct-feed-r3/` | 当前版本主构建入口（`build_original.py`、`build_native.py`）、宿主 DEX 改写器（`NativeSites.java`）、原生回调入口（`Feed940.kt`）、首页分页控制器（`RawHomePaging.kt`）及回归测试 |
| `work/coexist/direct-feed/` | 公共构建与字节码工具（`build.py`、`BuildFeed940.java`、`VerifyFeed940.java`、`baseline_profile.py`） |
| `work/coexist/filter-project/engine/` | 纯 Kotlin 规则引擎（`FilterEngine.kt`、`CardCategory.kt`、`CircuitBreaker.kt`），可在桌面 JVM 直接测试 |
| `work/coexist/filter-project/app/` | 规则设置界面、SQLite 存储、ContentProvider 通信、退出诊断与宿主卡片/Story 数据适配代码 |
| `work/coexist/` | 共存版二进制 Manifest 改写与签名校验工具（`prepare_client.py`、`validate_pair.py`） |
| `work/identity-qa/` 与 `work/direct-native/qa/` | 渠道元数据读写工具（`MatchDownloadChannel.java`）、签名验证辅助模块与离线崩溃栈诊断工具 |

> 如需查阅全部 40 个源文件的类、方法与行号索引，请参阅同目录的 [Readme4AI.md](https://www.google.com/search?q=Readme4AI.md)。

## 免责声明与开源协议

- 本项目仅供个人学习与技术研究使用。源码仓库不包含 APK；官方 9.4.0 原版底包与两个配套 APK 通过 [Release](https://github.com/inicci/BiliFilter-DirectFeed-9.4.0/releases/tag/v9.4.0) 提供。自行构建时需准备官方原版底包。
- 本项目采用 [MIT 协议](https://www.google.com/search?q=LICENSE) 开源。
