# CleanExit

[![CI/CD](https://github.com/OrangeBomb123/clean-exit-mod/actions/workflows/ci-cd.yml/badge.svg)](https://github.com/OrangeBomb123/clean-exit-mod/actions/workflows/ci-cd.yml)

客户端 Fabric 模组（Minecraft **26.3** / Fabric Loader **0.20.1** / Java **25**）：正常关闭游戏后，
在客户端关停看门狗（`ClientShutdownWatchdog`，post-main 约 15 秒）触发之前，确保 JVM 干净退出，
不再生成 `Client shutdown from post-main` 假崩溃报告。

- 纯客户端（`environment: client`），服务端不加载、不报错。
- 不依赖 Fabric API，也不联网、不执行外部命令。
- 只有正常关闭路径才生效；崩溃路径（`Minecraft.run()` 内的异常）不受影响。

## 构建

```sh
gradlew.bat build        # Windows
./gradlew build          # Linux / macOS
```

产物：`build/libs/clean-exit-0.1.0.jar`（放进 `mods/` 即可）。`build` 同时运行单元测试（14 个，纯 Java 逻辑）。

> 环境提示：若 `api.foojay.io` 不可达，可在用户级 `~/.gradle/gradle.properties`（不要提交到仓库）里用
> `org.gradle.java.installations.paths` 指向本机 JDK 25，并设 `org.gradle.java.installations.auto-download=false`；
> 网络可用的机器无需此设置，foojay 会自动下载。另外若 Gradle 发行版下载超时，可预先放入
> `~/.gradle/wrapper/dists/` 并调大 wrapper 的 `networkTimeout`。

## 26.3 关闭流程（对照真实客户端 jar 核对，不是凭记忆）

用 `javap` 核对过 `minecraft-merged.jar`（26.3）：

1. `Main.main` 调 `Minecraft.run()`；`run()` 返回后调 `Minecraft.exitWorldAndClose()`。
2. `exitWorldAndClose()`：打 `Stopping!` → `disconnect(...)`（单人时 `IntegratedServer.halt(false)`，
   等到 `isShutdown()`，即存档写完）→ `close()`（关音效/纹理/窗口/执行器）→ 返回。
3. `Main.main` 之后才调 `ClientShutdownWatchdog.startShutdownWatchdog("post-main", true, ...)`：
   daemon 线程 `Client shutdown watchdog #<n>` 睡 15 秒，若进程还活着就生成崩溃报告并 `System.exit(-8)`。
4. 崩溃路径：`Minecraft.run()` 内的 `Throwable` 走 `emergencySaveAndCrash` → `System.exit(-1)`，
   不会回到 `Main.main`，所以也到不了注入点。

因此模组只做**一处** mixin：`@Inject(method = "exitWorldAndClose", at = @At("RETURN"))`。
不在 `Minecraft.stop()` 注入（它只把 `running` 置 false，不代表收尾完成），也不拦异常。

## 收尾时间线（默认值）

```
exitWorldAndClose 返回（存档与客户端清理已完成）
  └─ t=0    CleanExit-Watch（daemon）启动，记录日志
  └─ t=5.0s 宽限期结束：枚举残留非 daemon 线程（名称/状态/栈顶 8 帧）
  └─ t=5.0s interrupt 残留线程（可关），再等 1.0s
  └─ t=7.5s 调 System.exit(0)（在 CleanExit-Exit daemon 线程里，shutdown hooks 照常跑）
  └─ t=9.0s 进程还活着 → Runtime.halt(0)
```

默认总耗时 9 秒 < 看门狗 15 秒。`graceMs + interruptWaitMs + forceTimeoutMs` 超过安全上限
12 秒时按比例缩放并记警告（FR-4）。若进程在宽限期内自然退出，`CleanExit-Watch` 随 JVM 结束，
不拖慢退出；`CleanExit-ShutdownHook`（daemon shutdown hook）只在 JVM 真正开始关停时写一行日志。

## 配置 `config/clean-exit.properties`

首次启动自动生成；文件用朴素 `key=value` 解析（`#`/`!` 开头为注释），所以正则里的反斜杠
不需要写两遍。缺失自动写默认值；读不了回退默认；单个坏值回退该项默认并记警告。**全程不会拦住游戏启动。**

| 配置项 | 默认 | 说明 |
| --- | --- | --- |
| `enabled` | `true` | 总开关；`false` 时与未装模组行为一致 |
| `graceMs` | `5000` | 正常收尾后等待自然退出的毫秒数 |
| `forceTimeoutMs` | `3000` | 强制阶段总预算：一半后 `System.exit(0)`，另一半后 `halt(0)` |
| `interruptWaitMs` | `1000` | interrupt 残留线程后等待的毫秒数 |
| `logStrayThreads` | `true` | 是否记录残留非 daemon 线程（名称 + 状态 + 栈顶） |
| `dryRun` | `false` | 只记录、不 interrupt、不强制退出（排障用） |
| `interruptStrayThreads` | `true` | 强制退出前是否先 interrupt 残留线程 |
| `ignoreThreads` | `^CleanExit-.*$` | 忽略的线程名正则，逗号分隔，**按原样使用** |
| `maxLogBytes` | `1048576` | 日志超过此大小则下次启动时轮转为 `clean-exit.log.1` |
| `maxStackFrames` | `8` | 每个残留线程记录的栈帧数（0~32） |

## 日志 `logs/clean-exit.log`

记录：初始化与配置加载结果（含警告）、检测到正常关闭的时间、宽限期结束时的残留线程清单
（名称 + 状态 + 栈顶帧）、最终动作（自然退出 / `System.exit(0)` / `Runtime.halt(0)`）及耗时。
不记录异常消息与任何账号/服务器信息（异常只记类型和类名）。启动时超过 `maxLogBytes` 会轮转，
保留一份 `clean-exit.log.1`。

## 目录

| 路径 | 作用 |
| --- | --- |
| `src/main/java/com/orangebomb123/cleanexit/CleanExit.java` | 客户端入口：读配置、开日志、装协调器 |
| `src/main/java/com/orangebomb123/cleanexit/CleanExitConfig.java` | 配置解析/默认值/安全上限 |
| `src/main/java/com/orangebomb123/cleanexit/CleanExitLog.java` | `logs/clean-exit.log` 写入与轮转 |
| `src/main/java/com/orangebomb123/cleanexit/ShutdownCoordinator.java` | 宽限期、残留线程过滤、exit/halt 收尾 |
| `src/main/java/com/orangebomb123/cleanexit/mixin/MinecraftShutdownMixin.java` | 唯一版本适配点（26.3 的 `exitWorldAndClose` RETURN） |
| `src/main/resources/clean-exit.mixins.json` | client mixin 配置（`JAVA_25`、`defaultRequire: 1`） |
| `src/main/resources/fabric.mod.json` | 模组元数据（client-only，无 Fabric API 依赖，声明 `icon`） |
| `src/main/resources/assets/clean-exit/icon.png` | 模组图标（128×128 PNG，由作者手绘） |
| `src/test/java/com/orangebomb123/cleanexit/*` | 单元测试：配置、日志轮转、线程过滤、dryRun 流程 |
| `TESTING.md` | AC-1 ~ AC-12 验收测试记录 |

## 测试

```sh
gradlew.bat test
```

单元测试覆盖：配置缺失/损坏/坏值/超上限截断、忽略正则、日志写入与轮转、残留线程过滤
（非 daemon / daemon / `CleanExit-*` / 系统线程 / 看门狗），以及 `dryRun=true` 的完整协调流程
（不退出 JVM）。真机验收项见 [`TESTING.md`](TESTING.md)。

## CI/CD 与发版

工作流：[`.github/workflows/ci-cd.yml`](.github/workflows/ci-cd.yml)

| 触发 | 云端动作 |
| --- | --- |
| 推送到 `main` / PR / 手动 `workflow_dispatch` | Ubuntu runner 上用 Temurin JDK 25 执行 `./gradlew build`（含 14 个单元测试），把 `build/libs/clean-exit-*.jar` 上传为构建产物 |
| 推送 `v*` 标签（如 `v0.1.0`） | 先构建并校验标签与 `gradle.properties` 的 `version` 一致，然后创建 GitHub Release，只附带主 jar `clean-exit-<version>.jar` |

版本号只在 `gradle.properties` 的 `version` 一处维护。发布新版本：

```sh
# 1. 修改 gradle.properties 里的 version，例如 0.1.1，提交并推送
git commit -am "Bump version to 0.1.1"
git push

# 2. 打标签并推送，云端自动构建并发布 Release
git tag v0.1.1
git push origin v0.1.1
```

带连字符的标签（如 `v0.2.0-beta.1`）会自动标记为 Pre-release。若标签与 `version` 不一致，构建会直接失败，不会发出错误的包。

## 许可

MIT，见 [`LICENSE`](LICENSE)。
