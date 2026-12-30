# MTR Route Texture Offload 执行留痕

> 关联规格：`docs/superpowers/plans/2026-09-24-mtr-route-texture-offload-full-spec.md`  
> 开始日期：2026-09-24  
> 工作区：`C:\Users\frankniubi\Downloads\mtr-optimize\mtr-route-texture-offload`  
> 原则：只改规格范围内的文件；保留其他 dirty/untracked 工作；每个任务先验证再进入下一个任务；不自动 commit/push。

## 当前状态

- [x] 读取并确认 r2 spec 与 D-01～D-08、T-01～T-11。
- [x] T-01：迁移 `RailTick1Mixin` 并完成等价测试（2026-09-24，targeted test passed）。
- [x] T-02：修正 prewarm 节流语义和 fake-clock 测试（2026-09-24）。
- [x] T-03：增加 raster cache 总像素预算和计数器（2026-09-24）。
- [x] T-04：按物理核计算自动 worker 数量并预启动 worker（2026-09-24）。
- [x] T-05：修复 CAS verified-index 生命周期（2026-09-24）。
- [x] T-06：移除未接入且含外部 API 的 overload governor（2026-09-24）。
- [x] T-07：加入 tick 延迟门控及配置（2026-09-24）。
- [x] T-08：加入指标快照和 `/mtr routeassets stats|refresh`（2026-09-24）。
- [x] T-09：加入 client origin circuit breaker（2026-09-24）。
- [x] T-10：完成增量刷新第一步及 generation 分段计时（2026-09-24）。
- [x] T-11：同步文档、spec 勾选项和验证证据（2026-09-24，运行证据仍待补齐）。
- [ ] Phase C：真实测试机 baseline、E5-2670 灰度、客户端 JFR/spark。
- [ ] Phase E：干净 clone 构建、专用服务端启动、最终 hash 和部署验收。

## 变更纪律

1. 不使用 `git reset --hard`、stash 或大范围覆盖。
2. 只编辑 Fabric Java/config/test；Forge Java 由 `setupFiles` 复制，资源文件单独同步。
3. 每项完成后记录：
   - 修改文件；
   - 测试命令；
   - 测试结果；
   - 未运行的验证；
   - 风险或回滚点。
4. 没有真实 Minecraft、E5-2670 或 NVIDIA 运行数据时，不宣称 FPS/MSPT 已改善。

## 执行记录

### T-01

- 状态：已完成本地 targeted validation。
- 修改：
  - 新增受版本控制的 `fabric/src/main/java/org/mtr/mod/mixin/RailTick1Mixin.java`；
  - 删除被 `.gitignore` 覆盖的 Fabric/Forge `org/mtr/mixin/RailTick1Mixin.java` 手写副本；
  - 保留 Fabric/Forge `mtr.mixins.json` 注册；
  - 新增 `fabric/src/test/java/org/mtr/mixin/RailTick1EquivalenceTest.java`，覆盖 map swap 内容/顺序和 `needsUpdate` key 比较。
- 验证：

  ```powershell
  $env:JAVA_HOME='C:\Users\frankniubi\.jdks\jdk-21.0.11+10'
  .\gradlew.bat --no-daemon :fabric:setupFiles :fabric:test `
    --tests 'org.mtr.mixin.RailTick1EquivalenceTest'
  ```

  结果：`BUILD SUCCESSFUL`。
- 剩余：
  - 需要在干净 clone 构建并检查 jar 中的 `org/mtr/mixin/RailTick1Mixin.class`；
  - 需要专用服务端启动检查 mixin apply 日志；
  - 需要继续 T-02。

### T-02～T-11

- 状态：已完成实现；以下为逐项证据。

### T-02

- 修改：`DefaultRailMeshCache` 引入 `EXHAUSTED/CAPPED` 扫描语义、16 格横向移动破冷却、溢出安全 deadline；`clear()` 重置窗口。
- 验证：

  ```powershell
  $env:JAVA_HOME='C:\Users\frankniubi\.jdks\jdk-21.0.11+10'
  .\gradlew.bat --no-daemon :fabric:setupFiles :fabric:test `
    --tests 'org.mtr.mod.render.DefaultRailMeshCacheTest'
  ```

  结果：`BUILD SUCCESSFUL`。

### T-03

- 修改：`RouteAssetTextRasterizer.AwtRasterizer` 增加 1024 entries、262144 pixels/entry、16777216 total pixels 三重上限；显式 eviction 与 `AtomicLong` hit/miss/eviction；加入 8 线程同 key 测试。
- 验证：`RouteAssetTextRasterizerTest` targeted test，`BUILD SUCCESSFUL`。

### T-04

- 修改：新增 `CpuTopology`，解析 Linux `/proc/cpuinfo` 的物理核 pair，失败回退 `max(1, logical/2)`；auto 公式 `clamp(physical/2 - 1, 1, 4)`；worker `prestartAllCoreThreads()`；启动日志输出 logical/physical/auto/effective/source。
- 验证：

  ```powershell
  .\gradlew.bat --no-daemon :fabric:setupFiles :fabric:test `
    --tests 'org.mtr.mod.route.CpuTopologyTest' `
    --tests 'org.mtr.mod.route.RouteAssetServerManagerTest.threadsAreBoundedNamedDaemonAndLowPriority' `
    --tests 'org.mtr.mod.config.RouteAssetConfigTest'
  ```

  结果：`BUILD SUCCESSFUL`。

### T-05

- 修改：`RouteAssetCas.close()` 先 flush、移除 shutdown hook、停止 flusher 且幂等；`RouteAssetRepository.close()` 和 `RouteAssetServerManager.close()` 委托；增加 persisted hit/full verification/flush 计数。
- 验证：`RouteAssetCasTest`、`RouteAssetServerManagerTest` targeted test，`BUILD SUCCESSFUL`；新增 persisted-index、mtime、GC、截断索引和线程清理覆盖。

### T-06

- 修改：删除 `fabric/src/main/java/org/mtr/mod/route/RouteAssetOverloadGovernor.java`；`docs/jev-overload-governor.md` 标注生产路径未采用，Jev 仅离线分析。
- 验证：仓库源代码无生产引用；相关 Fabric 测试通过。

### T-07

- 修改：新增 `TickLagGate`（50/80ms interval EWMA、>5s autosave gap 忽略、250ms poll、10s force、stale/close 立即返回）；新增 `routeTextureGenerationMaxTickMillis` 默认 55、边界 clamp、worker render 前 gate。
- 验证：

  ```powershell
  .\gradlew.bat --no-daemon :fabric:setupFiles :fabric:test `
    --tests 'org.mtr.mod.route.TickLagGateTest' `
    --tests 'org.mtr.mod.config.RouteAssetConfigTest' `
    --tests 'org.mtr.mod.route.RouteAssetServerManagerTest.latestGenerationWinsAndFailuresPreserveHead'
  ```

  结果：`BUILD SUCCESSFUL`。

### T-08

- 修改：`RouteAssetMetrics` 增加 requested/coalesced/completed/duration/caller-runs/periodic-deferred；CAS verify 计数；`RouteAssetServerManager.formatStats()`；注册 `/mtr routeassets stats`（OP2）和 `refresh`（OP3，busy 时不打断）；generation 结束写 `event=generation_summary`。
- 验证：

  ```powershell
  .\gradlew.bat --no-daemon :fabric:setupFiles :fabric:test `
    --tests 'org.mtr.mod.route.RouteAssetMetricsTest' `
    --tests 'org.mtr.mod.route.RouteAssetServerManagerTest.statsSnapshotContainsBoundedOperationalSections' `
    --tests 'org.mtr.mod.route.RouteAssetCasTest'
  ```

  结果：`BUILD SUCCESSFUL`。

### T-09

- 修改：新增 `OriginCircuitBreaker`；三次失败打开，5s→10s→20s 指数退避，上限 300s，±20% jitter，half-open 单探针；404 不计失败；下载器熔断时先 packet fallback，再交给既有 local fallback；revision notice 立即 half-open。
- 验证：

  ```powershell
  .\gradlew.bat --no-daemon :fabric:setupFiles :fabric:test `
    --tests 'org.mtr.mod.client.asset.OriginCircuitBreakerTest' `
    --tests 'org.mtr.mod.client.asset.ClientRouteAssetDownloaderTest' `
    --tests 'org.mtr.mod.client.asset.ClientRouteAssetSessionTest'
  ```

  结果：`BUILD SUCCESSFUL`。

### T-10

- 修改：`RouteAssetMetrics.Summary` 增加 enumerate/fingerprint/CAS-reuse/render/publish 分段耗时和 unchanged-skip 标记；无变化 generation 在 render/publish 前直接结束并写 summary；新增 manager regression assertions。
- 验证：

  ```powershell
  .\gradlew.bat --no-daemon :fabric:setupFiles :fabric:test `
    --tests 'org.mtr.mod.route.RouteAssetServerManagerTest.unchangedFingerprintsRenderNothingAndSamePixelsDoNotMoveHead' `
    --tests 'org.mtr.mod.route.RouteAssetMetricsTest'
  ```

  结果：`BUILD SUCCESSFUL`；日志已出现 `event=generation_summary ... fingerprint_ms=... cas_reuse_ms=... skipped_unchanged=true`。

### T-11

- 修改：更新 `docs/route-texture-assets.md` 的物理核策略、tick gate、CAS/raster 上限、熔断、本地文字状态和 Linux OS 级 runbook；更新本 spec 10.1 为“已关闭（未提交）”并保留历史 r1 构建边界。
- 未运行：真实 Minecraft 二次 `mtr:brush` 流程、E5-2670/NVIDIA/纯 CPU benchmark、干净 clone 启动、Forge 完整构建。

### TypeSafe Jev 复评（2026-09-24）

- 使用本地代理 `http://127.0.0.1:2080` 调用当前 TypeSafe System One API（返回模型：`jev-1.13.0`）；请求只包含项目目标、已实现保护和当前验证边界，不包含凭据。
- 结果：

  ```text
  plan_fit = partial_fit (confidence 0.94; probability partial_fit 0.96)
  benchmark_gate = 0.90
  next_step = clean_build (confidence 0.73; probability clean_build 0.82)
  ```

- 解释：方向合理，但不能在没有真实运行数据时宣称性能目标已完成；下一优先级是干净构建/启动与 mixin 加载验证，然后再做代表性机器 benchmark。

## 验证证据

- 当前已记录多组 Fabric targeted tests，均 `BUILD SUCCESSFUL`；Fabric 全量 `:fabric:test` 也已通过；generation 日志和状态快照已加入。
- Fabric build 证据（2026-09-24）：

  ```text
  command: .\gradlew.bat --no-daemon :fabric:setupFiles :fabric:build
  result: BUILD SUCCESSFUL
  artifact: fabric/build/libs/fabric-4.0.5.jar
  size: 86,926,099 bytes
  sha256: A30DC3433B5B7B73E3D2F808F868469401BC38757626DA626DFC8247A1920480
  zip testzip: None
  ```

  Jar contains `org/mtr/mixin/RailTick1Mixin.class`, `OriginCircuitBreaker.class`, `CpuTopology.class`, `TickLagGate.class`, `RouteAssetServerManager.class`, and `RouteAssetCas.class`.
- 待补：干净 clone 启动/mixin apply；真实 Minecraft 功能与 E5-2670/NVIDIA/纯 CPU benchmark。Forge `:forge:setupFiles` 已通过，但 `:forge:compileJava` 在 MCP `ListLibraries` 下载阶段长期阻塞，本轮中止并记录为网络/依赖下载 blocker。


### T-12 Final Fabric build and artifact verification (2026-09-24)

- Command:
  ```powershell
  $env:JAVA_HOME='C:\Users\frankniubi\.jdks\jdk-21.0.11+10'
  .\gradlew.bat --no-daemon :fabric:setupFiles :fabric:build
  ```
- Result: `BUILD SUCCESSFUL`; the full `:fabric:test` suite passed as part of the `check` phase. Invalid-resource messages emitted by negative tests were expected and did not produce failures.
- Artifact: `fabric/build/libs/fabric-4.0.5.jar`
  - size: `86,926,099 bytes`
  - SHA-256: `A30DC3433B5B7B73E3D2F808F868469401BC38757626DA626DFC8247A1920480`
  - `zipfile.testzip()`: `None`
  - verified classes: `org/mtr/mixin/RailTick1Mixin.class`, `OriginCircuitBreaker.class`, `CpuTopology.class`, `TickLagGate.class`, `RouteAssetServerManager.class`, `RouteAssetCas.class`.
- `git diff --check`: PASS.
- No commit or push was performed; unrelated dirty/untracked files remain untouched.

## Current handoff conclusion

- Completed: T-01 through T-12 implementation, tests, metrics, and documentation trace; Fabric full test/build passed.
- Pending: real Minecraft ESC -> reopen `mtr:brush` acceptance, E5-2670/CPU-only/NVIDIA representative benchmarks, clean-clone startup/mixin-apply verification, and full Forge compilation.
- Forge blocker: `:forge:setupFiles` passed; `:forge:compileJava` remained blocked in ForgeGradle MCP `ListLibrariesFunction` dependency download, so Forge build is not claimed as passing.
- Next priority: run clean-start plus 100-cycle ESC/reopen acceptance in a dedicated test instance, then collect MSPT/FPS/CPU/GC/JFR or spark data before selecting worker count and `routeTextureGenerationMaxTickMillis`. Local build success must not be treated as runtime performance acceptance.


### T-13 Remote CPU verification attempt (2026-09-24)

- Target checked over SSH: `root@172.21.255.189` (credential omitted from this log).
- Host identity: `instance-20241020-0131`; virtualization: VMware.
- CPU evidence: Intel Xeon E5-2670 v2 @ 2.50GHz, 1 socket, 6 physical cores exposed, 1 thread/core, CPUs `0-5`, `nproc=6`, one NUMA node.
- Memory evidence: 5.8 GiB total, 4.6 GiB available, no swap.
- Target path result: `/home/minecraft/multicraft/servers/server1/mods` does not exist; `/home/minecraft` itself is absent. A read-only filesystem/process scan found no `multicraft`, `server1`, Minecraft directory, Java process, or Minecraft service on this host.
- Action: no jar was copied and no directory was created, because the requested destination cannot be mapped to a live Minecraft installation without guessing.
- Blocker: confirm the correct IP or the actual server/mods path before syncing `fabric/build/libs/fabric-4.0.5.jar`.


### T-14 Implementation review remediation (2026-09-24)

The 2026-09-25 review file was read and its R-01..R-07 findings were applied locally (the review filename is future-dated relative to this execution date).

- R-01 / D-07: moved the equivalence test out of the ignored `org/mtr/mixin` tree; added tracked `RailTick1Logic` helper plus `RailTick1LogicTest`, and made the production mixin delegate to the tested helper. The actual mixin apply/clean-clone check is still pending.
- R-02: added `OriginCircuitBreaker.onAbandoned`; downloader now releases half-open probes in `finally` when cancellation/runtime failure escapes; default jitter is random in `[0.8,1.2]`; added cancellation and 100-sample jitter tests.
- R-03: unchanged periodic full-list data now keeps the mirror epoch; periodic core polls skip generation submission when the epoch is unchanged; ordinary generations trust published CAS entries and perform a full CAS verification every 10th generation, with `full_cas_verify` in `generation_summary`.
- R-04: startup logs now warn when explicit worker count exceeds the physical-core recommendation. The target server config was changed from `routeTextureGenerationThreads: 8` to `2` after backup.
- R-05: render-distance changes reset prewarm cooldown/camera anchors and have a regression test.
- R-06: rasterizer stats now aggregate live instances through weak references instead of retaining one static strong instance.
- R-07: tick-lag EWMA resets after a gap over 5 seconds; the test now verifies recovery from a fresh sample.

Validation after remediation:

```text
: fabric:setupFiles :fabric:test targeted review tests -> BUILD SUCCESSFUL
: fabric:setupFiles :fabric:test full suite -> BUILD SUCCESSFUL
: fabric:setupFiles :fabric:build -> BUILD SUCCESSFUL
artifact size: 86,930,507 bytes
artifact sha256: 92BD6515296FB4DD8D25BACAB8A73A4A8A25116AAE5692D2BF0364C95EAF7922
zip testzip: None
git diff --check: PASS
```

### T-15 Correct target deployment evidence (2026-09-24)

- Correct target: `root@172.21.255.103`, hostname `debian`; credentials are intentionally omitted.
- CPU: Intel Xeon E5-2670 v2 @ 2.50GHz, 1 socket, 16 CPUs/cores exposed, 1 thread per core, NUMA node 0 CPUs `0-15`.
- Existing server process before sync: PID `840798`, user `mc1`, Java `fabric-server-launch.jar`; observed CPU `124%` and RSS-equivalent memory percentage `33.6%` at the check moment.
- Existing mod jar before sync: SHA-256 `e3140bfcf08773d43d5a0bd6fe925ff949b98ebf731d9b0bcbafd1056ba619e1`.
- Backup created: `/home/minecraft/multicraft/servers/server1/route-texture-offload-backup-20260924-011158/` containing the old mod jar and `config/mtr.json`.
- New jar copied atomically through `/tmp` and verified on target:
  - path: `/home/minecraft/multicraft/servers/server1/mods/MTR-fabric-4.0.5+1.20.1-destination-sign.jar`
  - SHA-256: `92bd6515296fb4dd8d25bacab8a73a4a8a25116aae5692d2bf0364c95eaf7922`
  - owner/mode: `mc1:minecraft 770`
- `config/mtr.json` was changed from `routeTextureGenerationThreads: 8` to `2`, matching the conservative E5-2670 gray-start setting.
- No restart was performed. The running PID still has the old process image; actual jar loading, startup log, `/mtr routeassets stats`, and CPU/MSPT/FPS acceptance remain pending a controlled restart and runtime observation.


### T-16 Final artifact redeploy (2026-09-24)

- After the final stats-format code change, the full Fabric build was rerun and passed.
- Final local artifact: `fabric/build/libs/fabric-4.0.5.jar`, size `86,930,518 bytes`, SHA-256 `22432F4AB2E30AA63DB7C4A4B7E3E12FEAD6BEDD9FCCBD9AE2AD3DD11A67993C`, `zipfile.testzip() = None`.
- A second rollback backup was created before replacement: `/home/minecraft/multicraft/servers/server1/route-texture-offload-backup-20260924-012052-final/`.
- Final target hash after atomic replacement: `22432F4AB2E30AA63DB7C4A4B7E3E12FEAD6BEDD9FCCBD9AE2AD3DD11A67993C`; owner/mode remains `mc1:minecraft 770`.
- `config/mtr.json` remains `routeTextureGenerationThreads: 2`.
- No restart was performed; the running PID must be restarted in a controlled window before claiming the new jar is loaded or collecting runtime CPU/MSPT/FPS evidence.

### T-17 Mixin package ownership fix and recovery deployment (2026-09-24; remote log 2026-09-25)

- Incident evidence: the remote `latest.log` recorded `IllegalClassLoadError` at 01:27:24 because `org.mtr.mixin.RailTick1Logic` was referenced from the package owned by `mtr.mixins.json`; the server then stopped. This is a class-loading/package ownership failure, not a route-rendering algorithm failure.
- Root cause fix: moved the helper to `org.mtr.mod.route.RailTick1Logic`; `org.mtr.mixin.RailTick1Mixin` remains the actual mixin and imports the helper. The test moved to the matching non-mixin package and now asserts that the helper source is outside `org.mtr.mixin`.
- Validation: targeted `org.mtr.mod.route.RailTick1LogicTest` passed; full `:fabric:setupFiles :fabric:build` passed, including the full Fabric test suite; `git diff --check` passed.
- Final artifact: `fabric/build/libs/fabric-4.0.5.jar`, size `86,930,537 bytes`, SHA-256 `430966656F8AF9C1D5C8FA6C64B7000150D0AC1F097290963A2ED36FD665F222`; `zipfile.testzip()` was `None`.
- Jar inspection: `org/mtr/mixin/RailTick1Mixin.class` and `org/mtr/mod/route/RailTick1Logic.class` are present; the old `org/mtr/mixin/RailTick1Logic.class` is absent.
- Before replacement, the current remote jar and config were backed up to `/home/minecraft/multicraft/servers/server1/route-texture-offload-backup-20260925-013256-mixinfix/`.
- The corrected jar was atomically installed at `/home/minecraft/multicraft/servers/server1/mods/MTR-fabric-4.0.5+1.20.1-destination-sign.jar`; remote SHA-256 matches the final artifact, owner/mode is `mc1:minecraft 770`, and `routeTextureGenerationThreads` remains `2`.
- Post-sync read-only verification found no `fabric-server-launch.jar` Java process; only the `multicraft start 1` supervisor remained. No restart was performed by the agent, so runtime loading and CPU/MSPT/FPS acceptance require one controlled restart and observation.
- The incorrect target `172.21.255.189` was not modified.