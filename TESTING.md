# CleanExit 验收测试记录

对应需求文档第 8 节 AC-1 ~ AC-12。状态含义：

- **自动已验证**：在本仓库环境里由构建或单元测试直接证明。
- **静态已验证**：对照真实 26.3 客户端字节码核对过关键前提。
- **实机已验证**：在真实 PCL2 客户端 + 当前 mod 组合里实际运行并检查了结果。
- **待实机**：需要真实客户端 + mod 组合运行，本环境无法代替。

环境：Windows 11 / JDK 25（Temurin 25.0.5.1+2）/ Gradle 9.5.1 / fabric-loom 1.17.21 /
Fabric Loader 0.20.1 / Minecraft 26.3。构建命令 `gradlew.bat build`（含 `test`）。

## 自动与静态验证结果

| 验证 | 结果 |
| --- | --- |
| `gradlew.bat build`（含 14 个单元测试） | 通过，产物 `build/libs/clean-exit-0.1.0.jar`（约 21 KB） |
| 配置：缺失写默认 / 坏值回退 / 正则非法忽略 / 时间超上限比例缩放 | 单元测试通过（`CleanExitConfigTest`） |
| 日志：前缀行、flush、超 `maxLogBytes` 轮转到 `.log.1`、小文件追加 | 单元测试通过（`CleanExitLogTest`） |
| 线程过滤：非 daemon 收集、daemon 排除、`CleanExit-*` 排除、系统线程/看门狗排除、`ignoreThreads` 生效 | 单元测试通过（`ShutdownCoordinatorTest`） |
| `dryRun=true` 完整协调流程：记录残留线程、不 interrupt、不 `exit`/`halt`（测试 JVM 存活） | 单元测试通过（`ShutdownCoordinatorTest`） |
| 26.3 正常关闭路径：`Main.main → Minecraft.run → Minecraft.exitWorldAndClose → close`，之后才启动 post-main 看门狗 | 静态已验证（`javap -c` 核对 `minecraft-merged.jar`） |
| 存档先于注入点完成：`disconnect()` 单人时 `IntegratedServer.halt(false)` 并等 `isShutdown()`，之后才 `close()` 返回 | 静态已验证（`javap -c`） |
| 看门狗时长与退出码：`ClientShutdownWatchdog` 常量 `Duration.ofSeconds(15)`，post-main 路径 `forceShutdown=true` → 报告后 `System.exit(-8)`；线程名为 `Client shutdown watchdog #<n>` | 静态已验证（`javap -c`、常量池） |
| 崩溃路径不经过注入点：`Minecraft.run()` 内 `Throwable` → `emergencySaveAndCrash` → `System.exit(-1)` | 静态已验证（`javap -c` 异常表） |
| 崩溃路径不会执行 `exitWorldAndClose`：`Main.main` 的 `Game shutdown` 捕获块里 `Minecraft.crash(..., -6)` 直接 `return` | 静态已验证（`javap -c`） |
| 编译产物：mixin 注解目标为 `net/minecraft/client/Minecraft` 的 `exitWorldAndClose`，class major 69（Java 25） | 已核对（`javap -v`） |
| mixin 兼容级别：载入器自带的 `sponge-mixin` 支持 `JAVA_25` | 已核对（`javap` 列枚举） |
| jar 内容：仅 5 个类 + `fabric.mod.json`（`version` 已展开为 `0.1.0`）+ `clean-exit.mixins.json` + `assets/clean-exit/icon.png`；`depends` 无 `fabric-api` | 已核对（解包查看） |

## 逐条验收（AC-1 ~ AC-12）

| 编号 | 测试 | 状态 | 说明 |
| --- | --- | --- | --- |
| AC-1 | 当前 mod 组合正常关闭 | **实机已验证（2026-12-18 22:26）** | 61 个 mod 的 PCL2 自组端，多人服务器游戏中 Alt+F4 正常关闭：退出码 **0**，`crash-reports/` 无新文件，`logs/clean-exit.log` 记录 5 个残留线程（`Timer-1` + Baritone `pool-7-thread-1/2/4/5`）并 `System.exit(0)`。详见下文「实机验证记录」。 |
| AC-2 | 连续 10 次启动→关闭 | **部分实机已验证（4/10）** | `logs/clean-exit.log` 中已有 4 次完整关闭记录（19:37、19:41、21:10、22:26），每次都以 `System.exit(0)` + `JVM shutdown sequence started` 收尾；22:26 这次确认退出码 0 且无新崩溃报告。次数尚未凑满 10 次。 |
| AC-3 | 卸载/禁用后复现 | **待实机** | `enabled=false` 时代码直接返回，不装 shutdown hook、不建线程。 |
| AC-4 | 单人存档放方块后关闭重开 | **待实机** | 注入点在 `exitWorldAndClose()` RETURN；该方法内 `disconnect()` 已等待 `IntegratedServer.isShutdown()`（存档写完）后才返回。 |
| AC-5 | 多人服务器退服/关游戏 | **实机已验证（客户端侧）** | 22:26 这次是在一个 26.3 第三方多人服务器里游玩后直接关游戏：客户端干净退出、无错误窗口。服务器端日志不在本机，服务端无异常这一半未核对。 |
| AC-6 | 干净客户端自然退出 | **待实机** | 若无残留非 daemon 线程，进程会在宽限期内自然退出，`CleanExit-Watch` 为 daemon，不阻塞退出。 |
| AC-7 | 故意崩溃 | **待实机** | 静态核对：崩溃走 `System.exit(-1)`/`-6`，不经过 `exitWorldAndClose` 的 RETURN，模组不介入。 |
| AC-8 | `enabled=false` | **自动已验证（逻辑）/ 待实机** | 单元测试未直接覆盖 `enabled=false` 的启动路径；代码里 `onInitializeClient` 与 `onNormalShutdownDetected` 均检查 `enabled`。 |
| AC-9 | `dryRun=true` | **自动已验证** | 单元测试验证只记录不强制退出；`logs/clean-exit.log` 会列出残留线程。 |
| AC-10 | 配置缺失/损坏 | **自动已验证（解析层）/ 待实机** | 缺失→写默认；坏行→警告并跳过；坏值→回退默认；时间超上限→缩放。启动不会因配置失败而中断。 |
| AC-11 | 快速连续触发关闭回调 | **自动已验证（逻辑）** | `AtomicBoolean.compareAndSet` 单次启动；重复触发只记一行日志。真机触发时机仍待实机。 |
| AC-12 | 单独安装 / 带 Fabric API | **待实机** | `fabric.mod.json` 的 `depends` 只含 `fabricloader` / `minecraft` / `java`，无 `fabric-api`；jar 内无 Fabric API 编译期引用。 |

## 实机测试步骤（给验收用）

1. `gradlew.bat build`，拷贝 `build/libs/clean-exit-0.1.0.jar` 到客户端 `mods/`。
2. 启动游戏，确认 `logs/latest.log` 有 `[clean-exit] initialized`，`config/clean-exit.properties` 已生成。
3. 进单人存档放一个方块，正常关闭游戏：
   - 进程 10 秒内结束，退出码 0；
   - `logs/clean-exit.log` 应依次出现：`normal shutdown detected` → `grace period ended` → 残留线程清单
     （如有 Baritone 的 `pool-6-thread-*`、`Timer-1`）→ `calling System.exit(0)`（或自然退出时只有
     `JVM shutdown sequence started`）；
   - `crash-reports/` 无新文件。
4. 重复 10 次，确认每次都无新崩溃报告、日志每次都有记录（AC-2）。
5. 重开存档确认方块还在（AC-4）。
6. 进 Bingo 服→退服→关游戏（AC-5）。
7. 干净客户端（无问题 mod）关闭：日志应出现 `stray non-daemon threads: none` 或自然退出（AC-6）。
8. 制造真实崩溃（如 `/kill @s` 不会崩；用会抛异常的 mod 或改坏的资源包）：应照常生成崩溃报告、
   退出码非 0，`logs/clean-exit.log` 不出现 `calling System.exit(0)` / `calling Runtime.halt(0)`（AC-7）。
9. 把 `config/clean-exit.properties` 改 `enabled=false` 重复一次，应复现原问题（AC-8）；改
   `dryRun=true` 应只记录残留线程、进程仍被看门狗结束（AC-9）；删除/写坏配置文件应自动回退（AC-10）。
10. 临时把 `build/libs/clean-exit-0.1.0.jar` 与一个已装 Fabric API 的 `mods/` 对比、以及不放 Fabric API 单独放本模组，均应正常启动关闭（AC-12）。

## 实机验证记录（2026-12-18 22:26，正常游玩后关闭）

环境：Windows 11；PCL2 启动器；Minecraft 26.3 + Fabric Loader 0.20.1；`mods/` 共 61 个 jar（含 Baritone 等）；
已安装的 `clean-exit-0.1.0.jar` 与本地构建产物一致；运行中 Java 25.0.1。
（注：之后只加入了图标资源 `assets/clean-exit/icon.png` 并在 `fabric.mod.json` 声明 `icon`，Java 代码未改。）

### 游戏内操作

在多人服务器里用鼠标/键盘实际游玩：走到一棵丛林树前，用准星对准 `minecraft:jungle_log`（F3 调试信息确认方块 ID），
按住左键约 2.8 秒挖掉原木，掉落物出现并被拾取进入快捷栏。具体坐标、服务器名和截图不保存在仓库中。

### 随后正常关闭的实测数据

关闭方式：游戏窗口在前台时发送 `Alt+F4`（与点窗口右上角 X 相同的正常关闭路径，不是杀进程）。
退出码在关闭前对游戏进程调用 `WaitForSingleObject` + `GetExitCodeProcess` 取得。

| 时刻 / 指标 | 值 |
| --- | --- |
| 发送 Alt+F4 | 22:25:59.783 |
| 窗口标题变化 | 约 1.5 秒后已从多人游戏变为 `Minecraft* 26.3`（正在断开/保存） |
| CleanExit 检测到正常关闭（`Minecraft.exitWorldAndClose` RETURN） | 22:26:03.157（按键后约 3.37 秒，含 MC 自己断开服务器与清理的时间） |
| 宽限期结束 | 22:26:08.170（约 5012 ms） |
| 残留非 daemon 线程 | 5 个：`Timer-1`、Baritone `pool-7-thread-1/2/4/5`（`CachedWorld$PackerThread` / `CachedWorld.b`） |
| 执行 interrupt | 5 个（interrupt 后仍未退出） |
| `calling System.exit(0)` | 22:26:10.679（检测后 7522 ms） |
| shutdown hook 记录 `JVM shutdown sequence started` | 22:26:10.680（检测后 7524 ms） |
| **进程退出** | **22:26:11.538，退出码 0**（检测后 8381 ms；按键起 11.755 秒） |
| `crash-reports/` | 没有新增崩溃报告 |
| PCL2 | 游戏退出后仍是最小化状态，没有弹出错误窗口/崩溃提示 |
| 残留进程 | 游戏进程已结束，只剩 Gradle daemon |

说明：从 CleanExit 检测到关闭到进程退出是 **8.38 秒**，在 10 秒以内；
从按 Alt+F4 算起总共 11.75 秒，多出的约 3.4 秒是 Minecraft 自己断开服务器、保存角色数据的时间，
仍小于看门狗 15 秒，因此没有触发 `Client shutdown from post-main`。

## 已知限制 / 备注

- 注入点只针对 26.3 的 `Minecraft.exitWorldAndClose()`；`fabric.mod.json` 已限定 `minecraft: ~26.3`，
  换 26.x 新版本前需重新核对方法名（版本适配集中在这一个 mixin）。
- PCL 直接“强制结束进程”时模组没有机会运行，这属于用户强制结束，不在需求范围内。
- 本记录中标“待实机”的项仍需在装有 26.3 客户端的机器上逐条勾选；AC-1/AC-5 是 2026-12-18 22:26 在多人服务器上的实测，
  没有覆盖单人存档（AC-4）、干净客户端（AC-6）、真实崩溃（AC-7）以及改配置项（AC-8/9/10）的真机运行。
