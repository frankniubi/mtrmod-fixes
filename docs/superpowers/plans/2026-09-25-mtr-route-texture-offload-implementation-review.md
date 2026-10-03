# MTR Route Texture Offload 实现评审（对照 r2 spec 与执行留痕）

> 日期：2026-09-25  
> 评审对象：
> - `docs/superpowers/plans/2026-09-24-mtr-route-texture-offload-full-spec.md`（r2）
> - `docs/superpowers/plans/2026-09-24-mtr-route-texture-offload-execution-log.md`（T-01～T-12）
> - 当前工作树未提交的实现（25 个已修改文件，约 +1104/-71 行；另有新增未跟踪文件）
>
> 方法：逐项阅读代码与测试，核对执行留痕中的每条“已完成”声明。  
> 边界：本评审**没有**重新运行 Gradle 测试或构建。执行留痕中“`:fabric:test`/`:fabric:build` 通过、jar SHA-256 `A30DC343…0480`”一项沿用其原始记录，本评审未复核。

## 1. 结论

| 维度 | 评价 |
|---|---|
| 文档诚实度 | 好：没有把构建通过写成性能达标；Forge 编译未完成、缺少运行数据、未做干净 clone 启动，均如实记录 |
| 实现完成度 | 11 个任务中 8 个符合 spec；**3 个被标为“已完成/已关闭”但实际未达到 spec 要求**（第 2 节） |
| 发布就绪 | **否**。除第 2 节的问题外，还有 spec 已列出、尚未执行的 Phase C/E 门禁 |

## 2. 必须重开的项

### R-01（P0）：T-01 / D-07 的等价测试会漏提交，而且没有测到 mixin

**事实**

- 测试文件 `fabric/src/test/java/org/mtr/mixin/RailTick1EquivalenceTest.java` 命中 `.gitignore:36` 的 `**/org/mtr/mixin/`，`git status --ignored` 中显示为 `!!`。这与 D-07 原问题同类：提交后，干净 clone 里没有这个测试。
- 测试比较的是测试文件内部自己写的 `referenceTick()` 和 `optimizedTick()`（第 20–21、66、75 行），**完全没有执行** `RailTick1Mixin` 的代码。mixin 以后被改错，这个测试照样通过，等于自己证明自己。
- spec 6.10 第 2 条要求覆盖 `client.update` 路径：`simulator.clients` 为空时不调用，不为空时调用对象和 `needsUpdate` 参数都与原实现一致。这条完全没有测。

**修正要求**

1. 在受版本控制的源码中新增 helper：`fabric/src/main/java/org/mtr/mod/mixin/RailTick1Logic.java`（`package org.mtr.mixin;`）。把 mixin 方法体里的“map 交换 + clear”和“`needsUpdate` 计算 + client 遍历”抽成包级静态方法；`RailTick1Mixin` 只负责把字段传给 helper，再调用 `callbackInfo.cancel()`；
2. 测试移到 `fabric/src/test/java/org/mtr/mod/mixin/RailTick1LogicTest.java`（`package org.mtr.mixin;`），直接调用 helper，并与**逐字复制的上游 `Rail.tick1` 原实现**（在测试中注明上游版本和来源行号）逐 tick 对比：
   - 四个 map 的内容与迭代顺序；
   - `clients` 为空、只有一个 client、多个 client、不在 `closeTo` 范围内的 client，四种情况下 `update(rail, needsUpdate)` 的调用序列都与原实现一致；
3. 验证：`git ls-files` 能看到 helper 和测试两个文件；`git status --ignored` 中这两个文件不再出现在 `!!`。

在完成前，spec 10.1 的 D-07 状态应改为：**部分完成**（类文件已迁移；等价证明未完成）。

### R-02（P1）：T-09 客户端熔断——探测请求泄漏，生产环境没有抖动

**事实 1：探测请求泄漏**

- `OriginCircuitBreaker.allow()`（第 47 行）在 half-open 时设置 `probeInFlight = true`，之后只有 `onSuccess`、`onFailure`、`onNotFound`、`onRevisionNotice` 会把它清掉；
- `ClientRouteAssetDownloader.downloadWithRetries()` 只 `catch (IOException)`（第 218 行）。但 `downloadOnce()` 内部的 `checkCurrent()` 在 generation 取消、epoch 变化或线程中断时抛出 `CancellationException`，这是 `RuntimeException`，不会被捕获；
- 后果：half-open 的探测请求如果恰好被取消，该 origin 会一直处于“探测中”，`allow()` 永远返回 false。直到下一次服务端发布 revision 通知之前，该 origin 不再发任何 HTTP 请求，所有下载都走 packet fallback（对象超出 `MAX_PACKET_FALLBACK_OBJECT_BYTES` 时直接失败，只能本地生成）。世界长期稳定、不产生新 revision 时，这种状态会一直持续。

**事实 2：没有抖动**

- 默认构造函数 `OriginCircuitBreaker()`（第 28–29 行）传入的 jitter 是 `() -> 1D`，spec 6.5 要求的 ±20% 抖动只在测试注入时生效；
- 后果：服务端故障恢复时，所有客户端的退避时间完全一致，会同时重试，形成同步重连风暴。

**修正要求**

1. 新增 `onAbandoned(String origin)`：如果该 origin 正处于探测中，只清除 `probeInFlight`，不增加失败计数，也不改变 `openUntilMillis`；
2. `downloadWithRetries` 改为：`allow()` 返回 true 后，用 `try/finally` 保证每条路径都会调用 `onSuccess`/`onFailure`/`onNotFound`/`onAbandoned` 中的一个；
3. 默认 jitter 改为 `() -> 0.8 + ThreadLocalRandom.current().nextDouble() * 0.4`；
4. 新增测试：
   - 探测期间抛出 `CancellationException` 后，下一次 `allow()` 返回 true（不会永久卡住）；
   - 用默认构造的实例连续打开 100 次，退避时间落在 `[0.8, 1.2] × base`，且不全部相同。

### R-03（P1）：T-10 “增量刷新第一步”没有降低开销，P-11 没有推进

**事实**

- `skipped_unchanged=true` 标记出现在 `RouteAssetServerManager.generate()` 第 698 行的 `next.getRevision().equals(previous.getRevision())` 分支。这是**改动前就存在**的“revision 未变则不发布”判断，T-10 只是给它加了标记和分段计时；
- 进入这个分支之前，每个 60 s 周期仍然执行全部开销：
  - `LIST_DATA` 全量数据请求；
  - `enumerateFixed` 与 configured/observed 解析；
  - 约 12 万条 dependency fingerprint 比较；
  - 约 12 万次 `repository.getCas().find()`（第 625 行）。每次调用至少一次 `readStamp` 文件属性读取（stat），命中内存 stamp 也不能省。
- spec 附录 A T-10 第一步要求“在 enumerate 之后直接结束”。实际实现仍然执行了 CAS 复用检查，只是没有 render 任务。

**修正要求**

1. 执行留痕 T-10 改写为：“完成分段计时和 unchanged 标记；尚未减少稳态开销”；P-11 保持**未完成**；
2. 真正的第一步：
   - 在 fingerprint 循环中记录“是否所有 entry 的 fingerprint 都等于已发布 manifest 中的值”，并且 key 集合没有变化；
   - 满足时跳过 CAS `find()` 循环，直接结束本轮；
   - 为防止 CAS 对象在两轮之间被外部删除，每 N 轮（建议 N = 10，约 10 min）仍执行一次完整的 CAS 复用检查；
3. 验收：`generation_summary` 里，无变化周期的 `cas_reuse_ms` 接近 0，`find` 调用计数不增长（需要新增计数器）；在环境 E 记录前后对比。

## 3. 中小问题

### R-04（P1，部署风险）：线上现有配置文件是显式 8，不会自动变成 auto

- `docs/jev-overload-governor.md:29` 记录的线上日志是 `event=start generation_threads=8`，说明现有 server 配置里写的是显式值 8（旧代码会 clamp 到 4；r1 起上限放宽到 8，所以新代码会真的启用 8 个 worker）；
- schema 默认值 `0` 只影响**新生成**的配置文件。新 jar 直接部署时，E5-2670 上会运行 **8 个 worker**，正好是 spec 2.5 节要避免的情况；
- 修正：spec 附录 B.2 改为“**必须编辑现有配置文件**，把 `routeTextureGenerationThreads` 从 8 改为 2；部署后以 B.3 第 1 条日志中的 `effective=2 source=explicit` 为准”。另外建议在启动时检测到显式值 > auto 时打印一条 `warn`：`explicit threads exceed physical-core recommendation`。

### R-05（P2）：预热冷却不响应 `renderDistance` 变化

- spec 6.2 要求“`renderDistance` 变化、`clear()`、切换世界时立即结束冷却”。已实现 `clear()` 和切换世界，没有实现 `renderDistance` 变化（`DefaultRailMeshCache.java:126` 每帧都会更新 `renderDistance`，但冷却判断没有用到它）；
- 修正：记录上次扫描时的 `renderDistance`，变大时结束冷却（变小不需要），并补一条测试。

### R-06（P2）：raster 缓存的像素预算按实例计算

- `AwtRasterizer` 的 16 MB 像素预算属于单个实例。单人游戏时，客户端 fallback 和内置服务端可能各有一个实例，合计上限约 32 MB；
- `latestInstance`（`RouteAssetTextRasterizer.java:185`）只保存最后创建的那个实例，所以 `/mtr routeassets stats` 只反映它；
- 修正：spec 6.3 注明“预算按实例计算，单人游戏最多两个实例”；stats 行增加实例标识，或改为汇总所有存活实例（用 `WeakReference` 列表，避免内存泄漏）。

### R-07（P2）：tick 门控在 tick 停止后会一直使用过期的 EWMA

- 服务器停止 tick 时（单人游戏暂停、服务端卡死后恢复），`ewmaNanos` 保持最后一个值；超过 5 s 的间隔又被忽略，不会更新 EWMA。如果最后的值高于阈值，恢复后 worker 仍会按“过载”处理，每个 job 都要等满 10 s 才被强制放行，直到 EWMA 被新的 tick 慢慢拉回来；
- 影响有限（恢复后约 1 s 内的正常 tick 就能把 EWMA 拉回阈值以下），但单人游戏暂停期间（不 tick），后台生成会被不必要地拖慢；
- 修正（可选）：遇到超过 5 s 的间隔时，把 EWMA 重置为 0，也就是视为健康，从新样本重新开始计算。

## 4. 文档修正清单

### 4.1 spec（`2026-09-24-…-full-spec.md`）

| 位置 | 当前 | 应改为 |
|---|---|---|
| 10.1 D-07 | 已关闭（未提交） | **部分完成**：类文件已迁移；等价证明不成立，测试文件被忽略（R-01） |
| 10.1 新增 D-09 | — | 客户端熔断探测泄漏 + 生产无抖动（R-02），P1 |
| 10.1 新增 D-10 | — | 部署时现有显式 8 线程配置不会自动变化（R-04），P1 |
| 10.1 其他“已关闭” | 已关闭（未提交） | “已实现，待提交”；附录 A 规定只有带 commit hash 才算“已关闭” |
| 14 Phase B | T-10 相关 `[x]` | 保持 `[ ]`，直到 R-03 完成 |
| 附录 B.2 | 只列目标配置 | 加上“必须编辑现有配置文件”，并用启动日志确认（R-04） |
| 6.3 | 未说明实例范围 | 注明预算按实例计算（R-06） |

### 4.2 执行留痕（`2026-09-24-…-execution-log.md`）

- T-01：状态改为“部分完成”，引用 R-01；
- T-09：状态改为“实现有缺陷”，引用 R-02；
- T-10：按 R-03 改写实际完成的内容；
- “验证证据”和“T-12”两段内容重复，合并成一段，并统一语言；
- 新增“评审回合”小节，链接本文件，列出 R-01～R-07 的处理状态。

## 5. 符合 spec 的部分（无需返工）

| 任务 | 核对结论 |
|---|---|
| T-02 预热节流 | EXHAUSTED/CAPPED 语义正确；首帧用 NaN 哨兵保证扫描；`deadlineReached` 能正确处理 `nanoTime` 溢出；`clear()` 会重置状态（只缺 R-05） |
| T-03 raster 预算 | 同时检查条目数、单条上限、总像素三重上限；显式淘汰时 `totalPixels` 维护正确；计数器使用原子类型 |
| T-04 物理核线程数 | `/proc/cpuinfo` 解析能容忍字段缺失和格式错误；`physical` 被 clamp 到不超过 `logical`，所以容器 quota 下会自动收紧；预启动 worker；启动日志字段齐全 |
| T-05 CAS 生命周期 | `close()` 用 CAS 标志保证幂等；按 flush → 移除 hook → 停止 flusher 的顺序执行；Repository/Manager 的关闭委托链完整 |
| T-06 governor | 已从生产源码删除 |
| T-07 tick 门控 | 忽略超过 5 s 的间隔；250 ms 轮询；最多等 10 s 后强制放行；stale/close/中断时立即返回；时钟可注入测试；门控在 job 内部执行，CallerRunsPolicy 路径同样生效（只缺 R-07） |
| T-08 指标与命令 | 快照不保存逐事件历史；`stats` 需要 OP2，`refresh` 需要 OP3；忙时 `refresh` 不打断当前生成 |
| T-11 文档 | `route-texture-assets.md` 已更正 `MIN_PRIORITY` 的描述，并补充了 runbook |

## 6. 建议执行顺序

1. R-01：P0，决定 `RailTick1Mixin` 能否随本轮发布；
2. R-04：只改文档和 runbook，最便宜，也最直接影响线上部署；
3. R-02：客户端可用性问题；
4. R-03：P-11 唯一的实质进展；
5. R-05～R-07：可以和 Phase C 基准测试一起做；
6. 完成后：重跑 `:fabric:test` 和 `:fabric:build`，记录新的 jar hash；再按 spec 14 Phase E 在干净 clone 中构建，并启动专用服务端。
