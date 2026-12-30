# MTR 线路投影 / Route Texture Offload 全量规格与实施计划

> 状态：实现中，待专家评审与真实运行验收（r2：已纳入 E5-2670 v2 目标服务器评审意见）  
> 日期：2026-09-24  
> 修订：r1 初稿；r2 补充已实现但未登记的 CAS/generation 改动、E5-2670 线程策略、预热节流倒退、raster 缓存预算、稳态全量刷新、governor 状态；并补充 `RailTick1Mixin` 发布阻断（D-07）、tick 延迟门控的测量约束、客户端熔断、运维命令、附录 A 逐任务细则、附录 B E5-2670 runbook  
> 工作区：`C:\Users\frankniubi\Downloads\mtr-optimize\mtr-route-texture-offload`  
> 分支：`feat/server-route-texture-offload`  
> 目的：先冻结问题定义、目标、架构、验收门槛和回滚方式，再决定是否提交当前工作树中的实现。

## 1. 摘要

本项目的线路投影/线路标识渲染系统目前有两个直接用户问题：

1. 使用 `mtr:brush` 编辑线路或目的地牌的自定义展示字样，按 `ESC` 关闭后再次打开，之前手动填写的字样会消失。
2. 线路投影及相关纹理生成/上传在纯 CPU 机器上占用过高；即使有 NVIDIA GPU，帧率仍偏低。

同时，项目已经存在 `server + client` 的 route-texture offload 管线。本规格不重新设计整个协议，而是在现有管线上补齐：

- UI 状态持久化的正确语义；
- 客户端 render hot path 的节流和缓存；
- 服务端多核调度、队列上限和过载保护；
- CPU/GPU 双路径降级；
- 可观测性、基准测试、灰度和回滚。

目标是“高可用、低占用、可回退”，而不是只追求峰值吞吐。

## 2. 现状与已确认根因

### 2.1 自定义字样丢失

`TextFieldWidgetExtension` 构造函数的最后一个文本参数是 suggestion/placeholder，不是当前编辑值。旧逻辑把已保存的 header 传给了该参数：

```text
构造 TextField(suggestion = savedHeader)
tick:
  actualText = getText2()   // 仍为空
  model.setCustomHeader(actualText)
```

因此在第二次 `mtr:brush` 打开后，tick 逻辑会把模型中的已保存 header 写成空字符串。

涉及界面：

- `fabric/src/main/java/org/mtr/mod/screen/RouteSignConfigScreen.java`
- `fabric/src/main/java/org/mtr/mod/screen/DestinationSignConfigScreen.java`
- Forge 对应镜像文件

正确语义必须是：

```text
构造 TextField(suggestion = null)
textField.setText2(savedHeader)
```

### 2.2 客户端 CPU/render hot path

已确认的主要风险：

- `DefaultRailMeshCache.prewarmNearbyRails()` 在 render path 上扫描大量 rail wrapper；即使实际准备动作不频繁，扫描本身也会重复发生。
- 相同 station/interchange 文本在不同 route asset variant、分辨率或语言组合中被重复 rasterize。
- GPU mesh 和 route texture 已有 offload，但上传预算、预热扫描和 fallback 仍会影响帧时间。

客户端预期收益边界：

- 预热扫描是稳态下每帧 O(全部 rail) 的 map 查找和 `getHexId`，收益与 rail 数量成正比，通常为每帧亚毫秒级；
- raster LRU 主要作用于服务端和客户端本地 fallback 生成，对正常帧时间影响很小；
- 客户端 FPS 的主要成本通常在列车、站牌、PIDS 渲染，不在本规格范围内。宣称“帧数明显提升”之前，必须先用 spark/JFR 证明 route 子系统在客户端帧时间中的占比。

### 2.3 服务端调度

已有 route asset 生成器具备低优先级 daemon worker、latest-wins/coalescing 等逻辑，但仍需要：

- 自动 worker 数量策略；
- 有界队列；
- 明确的满载行为；
- 配置、测试和运行时指标。

无限队列不能作为高可用设计：它会把突发请求转换为堆内存增长和长尾延迟。

### 2.4 服务端已 profile 的真实瓶颈

来源：线上 2026-09-17 overload 事件（Multicraft 报 overloading，TPS 约 16）与 coordinator 栈采样，见 `docs/jev-overload-governor.md`。

| 成本 | 观测 | 性质 |
|---|---|---|
| 冷启动 CAS 校验 | `find() -> validateObject() -> sha256 + ImageIO.read`，63% 时间在 libz；约 118,896 个对象、369 s、约 1 核 | 每次重启一次 |
| 稳态周期刷新 | 每 60 s 全量 `LIST_DATA` + `enumerateFixed` + 约 12 万条 dependency fingerprint | 持续 |
| 被取代的 generation | 发布前被新 generation 取代，已渲染结果全部作废，下一轮重渲 | 突发/可能活锁 |
| MTR 模拟 | 约 0.82 核（`Rail.tick`、depot、寻路） | 原则上不在范围；但工作树已注册 `RailTick1Mixin`，见 6.10 |
| route assets 合计 | 约 0.36 核（进程合计约 1.27 核） | 本规格范围 |

结论：

- 本规格能降低的是 route-asset 子系统的 CPU·秒（冷启动、重复渲染、重复栅格化），**不能**把 TPS/MSPT 上限提高到超过 MTR 模拟和主线程 tick 决定的水平；
- 冷启动之后，60 s 全量刷新是剩下的主要稳态成本，必须单独处理（见 6.8）。

### 2.5 目标服务器硬件特征：E5-2670 v2

- Ivy Bridge-EP，10C/20T/插槽，基频 2.5 GHz，单核睿频 3.3 GHz，全核睿频约 2.9 GHz，20 MB 共享 L3；可能为双路（40 逻辑 CPU）。
- Minecraft 主线程和 MTR 模拟线程受单核性能限制；多核只对 off-thread 工作有用。
- 后台 worker 与主线程争用的三条路径：
  1. 超线程：worker 被调度到主线程所在物理核的 sibling，主线程 IPC 下降；
  2. 睿频：活跃核变多，主线程频率从 3.3 GHz 降向 2.9 GHz；
  3. L3/内存带宽：PNG 编码和 zlib 压缩会冲刷共享 L3。
- 在 Linux HotSpot 默认配置下，`Thread.setPriority(Thread.MIN_PRIORITY)` **不改变** OS 调度优先级（需要 `-XX:ThreadPriorityPolicy=1` 且有 root 权限），所以现有“低优先级 worker”实际与主线程同级竞争。

因此在这台机器上，“更多 worker”并不等于“更好”：墙钟更短，但生成期间 MSPT 会变差。

## 3. 范围

### 3.1 In scope

- Route sign / destination sign 自定义文本保存与重开。
- 线路投影相关的 rail mesh、route texture rasterization、GPU upload 和 fallback。
- `server + client` 现有 route-texture offload 管线。
- Fabric 主实现和 Forge 镜像。Forge 的 `org/mtr/mod`、`org/mtr/core`、`org/mtr/legacy` 源码由 `forge/build.gradle` 在 `setupFiles` 时从 Fabric 复制（`forge/src/main/java/org/mtr/mod` 已被 git 忽略），所以只改 Fabric；需要单独维护的只有 `forge/src/main/resources/mtr.mixins.json` 等资源。
- 配置、指标、基准测试、灰度发布和回滚说明。

### 3.2 Out of scope

- 不在本阶段引入多节点分布式渲染集群。
- 不重写 MTR 的整个 OpenGL renderer。
- 不改变现有 `BlockEntityUpdateS2CPacket` 同步协议，除非基准证明现有 payload 不足。
- 不把 persistent-mapped buffer、indirect draw 或新的渲染后端直接合入生产路径；必须先完成 wrapper 兼容性和同步语义验证。
- 不在未完成真实 Minecraft 验收前宣称线上 FPS/帧时间已改善。

## 4. 可验收目标

### 4.1 功能目标

| ID | 目标 | 验收 |
|---|---|---|
| F-01 | 自定义线路 header 在 `ESC -> 再次 mtr:brush` 后保持不变 | 连续 100 次打开/关闭/重开，文字完全一致 |
| F-02 | 自定义目的地 header 在 `ESC -> 再次 mtr:brush` 后保持不变 | 连续 100 次打开/关闭/重开，文字完全一致 |
| F-03 | 客户端/服务端重连后 header 仍保持 | 重连、重新进入世界、服务端重启各执行一次 |
| F-04 | 旧客户端或 route asset 下载失败时仍可显示 | 回退本地生成，不崩溃、不阻塞主线程 |
| F-05 | 自定义文本变化会产生新的 canonical asset identity | 新旧文字不能复用同一错误纹理 |

### 4.2 性能目标（建议值，需专家确认）

这些是评审用的初始门槛，不是未经测量的完成声明：

| ID | 目标 | 建议门槛 |
|---|---|---|
| P-01 | render thread 不扫描全量 rail wrapper | 稳态（遍历无候选）的预热扫描最多每秒一次；有候选或相机移动 >= 16 格时不受此限 |
| P-02 | route texture rasterization 重复率 | 相同 raster key 命中率 >= 80%（稳定场景） |
| P-03 | 客户端额外分配 | 稳定场景下不产生逐帧无界增长 |
| P-04 | CPU-only 帧时间 | route subsystem p95 <= 2 ms，p99 <= 5 ms；以基准机实测修订 |
| P-05 | NVIDIA 帧时间 | GPU upload 不造成连续 frame spike；单帧上传预算可配置 |
| P-06 | 服务端队列 | 队列长度有上限，不能无限增长 |
| P-07 | 服务端稳定性 | 生成失败、HTTP 失败、客户端不支持时可回退，不触发重启风暴 |
| P-08 | 生成期间主线程影响 | E5-2670 上 generation 进行中 MSPT p95 相对“generation 关闭”基线增加 <= 5 ms，p99 <= 10 ms |
| P-09 | 冷启动 | 已有 verified-index 时，重启后第一轮 generation 的 CAS 校验耗时 <= 10 s（基线 369 s） |
| P-10 | raster 缓存堆占用 | 缓存像素总量有硬上限，默认 <= 16 MB 堆 |
| P-11 | 稳态刷新成本 | 无世界数据变化时，每 60 s 周期不触发全量 enumerate + fingerprint（实现 6.8 后生效） |
| P-12 | 预热吞吐 | 节流不得降低有候选 rail 时的预热提交速率（相对 r1 前行为） |

门槛按硬件分层（回答 13 节问题 9）：

| 层级 | 代表机器 | 重点门槛 |
|---|---|---|
| S-weak | E5-2670 v2 类（单核弱、核多）服务器 | P-06、P-08、P-09、P-11 |
| C-cpu | 2~4 逻辑 CPU、核显 | P-01、P-03、P-04 |
| C-gpu | 8+ 逻辑 CPU、NVIDIA | P-05、P-12 |

### 4.3 可用性目标

- 单个 asset 生成失败不得阻塞其他 asset。
- 新一代 generation 到来时，旧一代可以被取消/丢弃，但不能发布不完整 manifest。
- worker 满载时必须有明确 backpressure，不允许 silently drop 未完成的 `Future`。
- 客户端下载、解码、GPU upload 失败时继续使用旧缓存或本地生成。
- 配置异常时使用安全默认值。

## 5. 目标架构

```text
┌──────────────────────────────┐
│ mtr:brush UI                  │
│ RouteSignConfigScreen        │
│ DestinationSignConfigScreen  │
└──────────────┬───────────────┘
               │ setText2(actual value)
               ▼
┌──────────────────────────────┐
│ Screen model / BlockEntity   │
│ custom header + config       │
└──────────────┬───────────────┘
               │ existing BE update packet
               ▼
┌──────────────────────────────┐
│ Server route asset manager   │
│ snapshot -> key -> scheduler │
└──────────────┬───────────────┘
               │ bounded, low-priority workers
               ▼
┌──────────────────────────────┐
│ AWT/headless rasterizer       │
│ CAS + immutable publication   │
└──────────────┬───────────────┘
               │ manifest / HTTP asset
               ▼
┌──────────────────────────────┐
│ Client asset session/cache    │
│ disk CAS -> decode -> GPU    │
└──────────────┬───────────────┘
               │ upload budget
               ▼
┌──────────────────────────────┐
│ Render path                  │
│ static mesh + cached texture │
└──────────────────────────────┘
```

### 5.1 不变量

1. suggestion/placeholder 永远不能作为持久化值。
2. canonical key 必须包含所有影响像素结果的输入，包括 custom header。
3. 相同 canonical key 必须产生相同 raster output。
4. 网络、磁盘、AWT rasterization 不得在 render thread 执行。
5. GPU upload 必须受单帧预算和显存 LRU 限制。
6. generation 必须以不可变 snapshot 为输入，不能读写正在变化的 BlockEntity。
7. manifest 必须原子发布；客户端只能看到完整版本。
8. 新 generation 不能让旧 generation 的完成回写覆盖最新状态。
9. 所有 server worker 都必须可命名、可观测、可停止。
10. Fabric 和 Forge 的行为必须保持一致。

## 6. 具体实现方案

### 6.1 自定义文本持久化修复

**修改点**

- `RouteSignConfigScreen`
  - suggestion 参数改为 `null`。
  - 构造后调用 `setText2(lastValidCustomPlatformHeader)`。
- `DestinationSignConfigScreen`
  - suggestion 参数改为 `null`。
  - 构造后调用 `setText2(model == null ? "" : model.getCustomHeader())`。
- Forge 同步相同语义。

**不改变**

- 不增加新的 packet 字段。
- 不改变 `BlockEntityExtension.markDirty2()` 的同步路径。
- 不在 tick 中用空字符串覆盖非空模型值；后续应增加 dirty/commit 语义，避免“空值只是未输入”的歧义。

**建议增加的回归保护**

- UI 模型测试：saved header -> screen open -> `getText2()` 等于 saved header。
- 空值测试：真正清空文本后才允许写入空字符串。
- 重开循环测试：100 次 open/close 结果一致。

### 6.2 Render hot path 节流

**`DefaultRailMeshCache`**

- `finishFrame()` 每帧继续处理已准备好的 upload。
- 附近 rail wrapper 的全量扫描通过 `PREWARM_INTERVAL_NANOS` 节流。
- `clear()` 重置预热计时器。
- 不延迟当前可见对象的 upload；节流只针对重复的“寻找候选对象”扫描。

**r1 实现的缺陷（必须修正）**

当前工作树无条件地每秒最多扫描一次。`prewarmNearbyRails()` 每次最多提交 `MAX_PROACTIVE_OUTSTANDING = 2` 个任务，所以预热吞吐从“每帧最多 2 个”降到“每秒最多 2 个”（60 FPS 时约降为 1/60）。玩家移动或转头时，更多 rail 只能在第一次可见时再准备，可能增加卡顿，违反 P-12。

**修正语义**

```text
result = prewarmNearbyRails()     // 返回 EXHAUSTED 或 CAPPED
if result == EXHAUSTED:           // 完整遍历，没有剩余候选
    nextPrewarmNanos = now + PREWARM_INTERVAL_NANOS
else:                             // 因 per-frame / outstanding 上限提前返回
    nextPrewarmNanos = now        // 下一帧继续
```

- 真正要节流的只是“全部已缓存、遍历无果”的稳态扫描；
- 因上限提前返回时，扫描本身已经被上限截断，成本有界，不需要冷却；
- `!hasOptimizedRendering()` 或 `estimatedCacheBytes >= MAX_CACHE_BYTES` 的早退视为 EXHAUSTED（没有可做的事，进入冷却）；
- **必须**（r2 为“不卡”升级为必选）：相机水平移动 >= 16 格（一个 chunk）时立即结束冷却，否则高速列车上的玩家要等最多 1 秒才能预热前方 rail；
- `renderDistance` 变化、`clear()`、切换世界时立即结束冷却。

**可测试性要求**

决策逻辑抽成两个无副作用的包级静态函数，由 fake clock 单测覆盖，不依赖 `MinecraftClient`：

```java
static boolean shouldPrewarm(long nowNanos, long nextPrewarmNanos, double cameraMovedX, double cameraMovedZ);
static long nextPrewarmNanos(long nowNanos, PrewarmScan scan);   // enum PrewarmScan { EXHAUSTED, CAPPED }
```

时间比较使用 `nowNanos - next >= 0`，不用 `nowNanos >= next`，避免 `System.nanoTime()` 溢出时比较结果出错。

**后续可选优化**

- 若 profiling 仍显示扫描成本高，将 rail wrapper 列表改成空间索引/区块索引。
- 只扫描相机可见区块和视距内 chunk。
- 不在没有 camera/world 变化时重复计算候选集。

### 6.3 文本 rasterizer 缓存

**`RouteAssetTextRasterizer.AwtRasterizer`**

- 使用 access-order `LinkedHashMap` 实现 LRU。
- key 至少包含：
  - 文本内容；
  - 宽高和最大宽度；
  - 字体尺寸；
  - padding；
  - 对齐方式；
  - 语言；
  - 其他影响字形的 renderer 参数。
- 上限（r2 修订）：
  - `MAX_CACHE_ENTRIES = 1024`
  - `MAX_ENTRY_PIXELS = 262144`：单条结果超过此值不进入缓存（r1 代码中叫 `MAX_CACHE_PIXELS`，但语义是单条上限）；
  - `MAX_TOTAL_CACHE_PIXELS = 16_777_216`：缓存像素总量预算。`TYPE_BYTE_GRAY` 为 1 字节/像素，所以约 16 MB 堆。
- 计费单位：按像素，也就是堆字节。raster 结果不直接进显存，显存成本由客户端 GPU texture LRU 单独计费（回答 13 节问题 4）。
- 淘汰：插入后只要 `entries > MAX_CACHE_ENTRIES` 或 `totalPixels > MAX_TOTAL_CACHE_PIXELS`，就按 access-order 淘汰最旧条目，并同步维护 `totalPixels`。
- rasterized result 必须视为只读对象。
- 缓存命中、未命中、淘汰和像素占用必须计数。

**r1 实现的缺陷（必须修正）**

r1 只有条目数上限和单条像素上限，最坏情况 1024 × 262,144 字节约 256 MB 堆，违反 P-10。`RasterizedText.getPixels()` 每次调用都会 clone，所以缓存命中仍有一次数组拷贝；这可以接受，但热点调用方应尽量复用同一次返回值。

**线程安全**

- cache lookup/insert 使用受控同步。
- rasterization 本身在 worker 中执行。
- 禁止把可变 `BufferedImage` 暴露给多个线程直接写入。

### 6.4 服务端多核调度

**配置**

`routeTextureGenerationThreads`：

- `0`：自动选择；
- 显式值：限制在 `1..8`（运维 override，`MAX_GENERATION_THREADS = 8` 不变）；
- 自动值（r2 修订）：

```text
physical = Linux 下解析 /proc/cpuinfo 中不同的 (physical id, core id) 对数
           无法解析时 = max(1, availableProcessors / 2)   // 假设开启 SMT
auto     = clamp(physical / 2 - 1, 1, 4)
```

  - r1 的 `max(1, min(8, availableProcessors - 2))` 按逻辑 CPU 计算。在 E5-2670 v2 上会得到 8，并触发 2.5 节的超线程、睿频、L3 争用；
  - auto 上限从 8 降到 4：auto 服务于“开箱不伤 TPS”，更高并发由运维显式设置；
  - 容器或 cgroup 限额下，`availableProcessors` 已反映 quota，这时取 `min(auto, availableProcessors - 2)`；
  - 启动日志必须同时打印 `logical`、`physical`、`auto`、`effective`。

**E5-2670 v2 推荐值**

- 灰度起点显式设 `routeTextureGenerationThreads = 2`，再按 P-08 实测依次尝试 3、4；
- 超过 4 只在“冷启动墙钟”比 MSPT 更重要、并且 P-08 仍满足时才考虑。

**OS 级降级（Java 线程优先级在 Linux 上无效）**

在部署文档中提供以下任一方式，并在灰度时验证：

- `renice +10` 作用于 `mtr-route-assets-worker-*` 线程的 TID（启动后由运维脚本执行）；
- systemd/cgroup v2：把 worker 放入 `cpu.weight` 较低的子 cgroup（需要容器支持）；
- `taskset`：把 worker 绑到与主线程不同的物理核（双路时优先放到另一个 NUMA 节点）。

代码中保留 `setPriority(MIN_PRIORITY)`，但文档必须写明它在 Linux 默认配置下不生效。

**Tick 延迟门控（新增，回答 13 节问题 2、6）**

测量约束（已核对代码）：mapping 层只提供 `REGISTRY.eventRegistry.registerStartServerTick`（`Init.java:282`），没有 end-tick 事件。所以分两阶段：

*阶段 1（必做，不引入 mixin）：tick 间隔门控*

- 在 `RouteAssetServerManager.tick()`（由 start-tick 回调调用）中记录相邻两次调用的 `System.nanoTime()` 差，维护 EWMA（α = 0.2）；
- 服务器健康时间隔约 50 ms（服务端会 sleep 补足）；间隔 EWMA 超过阈值即说明主线程已跟不上 20 TPS。这个信号只能发现“已经掉 TPS”，不能发现 MSPT 30→45 这种尚未掉 TPS 的恶化；
- 实现细节：
  - `TickLagGate`：独立的小类，内部一个 `volatile long ewmaNanos`，由 tick 线程单写、worker 多读，不加锁；
  - 首个间隔、世界加载/保存导致的单次超长间隔（> 5 s）不计入 EWMA，防止一次 autosave 触发长时间暂停；
  - worker 在**开始每个 render job 之前**调用 `awaitHealthy()`：`ewma > 阈值` 时每 250 ms 重查一次；最长等 10 s 后强制放行一个 job（防饿死），并计数 `tick_gate.forced`；
  - 等待期间检查 `isStale(generation)` 和 `closed`，一旦成立立即返回，不拖慢关服和取代流程；
  - 不中断正在进行的 render，保证不发布残缺结果；门控只影响速度，不影响 latest-wins/generation 语义；
  - coordinator 在 CallerRunsPolicy 下自己执行 render 时同样经过门控。

*阶段 2（可选，阶段 1 基准完成后评审）：真实 MSPT*

- 新增一个通用 mixin，注入 `MinecraftServer` tick 方法的 HEAD/RETURN，测量真实 MSPT；
- 只有 Fabric 与 Forge 两边都验证 refmap/SRG 映射通过后才启用；启用后，阈值允许设成 < 50 ms。

配置语义见 7.1 的 `routeTextureGenerationMaxTickMillis`。

**队列**

- `ThreadPoolExecutor`；
- `ArrayBlockingQueue(max(32, generationThreads * 4))`；
- 低优先级 daemon thread；
- `CallerRunsPolicy` 作为 coordinator 线程的背压策略；
- coordinator 不得运行在 Minecraft tick/render thread。
- 已知副作用：队列满时 coordinator 自己执行一次 render，这段时间内不检查 staleness，实际并发为 `threads + 1`。当前评估可接受；如果 P-08 不达标，改为“coordinator 阻塞 `put()` 并定期检查 `isStale`”。

**为什么暂不使用无限队列**

- 纹理请求可能来自短时间内的大量变更；
- 无限队列会把 CPU 饥饿延迟转化为堆增长；
- 有界队列可以让系统在压力下变慢，但保持可预测和可恢复。

**必须保留的 generation 语义**

- latest-wins；
- refresh coalescing；
- generation token；
- 发布前完整性校验；
- 旧结果不能覆盖新结果。

### 6.5 客户端 GPU/CPU 回退

客户端顺序：

1. content-hash GPU cache 命中，直接使用；
2. 本地磁盘 CAS 命中，异步 decode；
3. HTTP/CDN asset 可用，限并发下载；HTTP 失败后，`ClientRouteAssetDownloader` 已有的 packet fallback 在对象不超过 `MAX_PACKET_FALLBACK_OBJECT_BYTES` 时接手（已核对：现有实现是“HTTP 重试 → packet fallback”，没有熔断）；
4. server asset 暂时不可用，使用本地 route generator；
5. 所有路径失败时保留旧纹理/占位纹理，不阻塞 render thread。

GPU upload：

- 继续使用每帧 upload budget；
- 纹理对象按 content hash 复用；
- LRU 驱逐必须在 render thread 安全执行；
- decode 与网络不能进入 render thread。

熔断与冷却（r2 新增，回答 13 节问题 5；“不卡”）：

- 以 origin（host:port）为单位计数连续失败（连接失败、超时、5xx、hash 校验失败）；
- 连续 3 次失败后打开熔断：冷却时间从 5 s 起指数退避（5→10→20…），上限 5 min，并加 ±20% 抖动，避免所有客户端同时重连；
- 冷却期间，新请求直接走第 4 步本地生成，不发 HTTP；冷却结束后只放行 1 个探测请求（half-open），成功才关闭熔断；
- 404 不计入熔断：它表示该 asset 不存在，属于正常回退；
- 服务端下发新 revision 通知时立即 half-open，不必等冷却结束；
- 指标：`client.origin.circuit_open`、`client.origin.probe`、`fallback.local_generation.count`。

本地生成的限速：fallback 路径的 rasterization 只在客户端后台线程执行，同时最多 1 个（2 逻辑 CPU 机器）或 2 个任务；单帧 GPU upload 仍受原预算约束，保证 fallback 高峰也不掉帧。

### 6.6 CAS 持久化校验索引（已实现，r1 未登记）

`RouteAssetCas` 新增 `v{n}/verified-index.json`：

- 内容：每个已校验对象的 `(absolute path, size, mtime millis, fileKey)`；
- `find()` 的顺序：内存 `verifiedObjects` → 持久化索引（stamp 匹配时直接信任）→ 完整校验（sha256 + ImageIO）；
- 信任模型与原有内存缓存相同（size/mtime/fileKey），只是重启后仍然有效；
- `put()`/`putPng()` 写入时照常完整校验，并同时更新持久化索引；GC 删除对象时移除对应条目；
- 刷盘：dirty 时每 30 s 一次，写 tmp 文件后原子 move；另有 shutdown hook 和 `close()` 兜底。

收益：直接消除 2.4 节 369 s 冷启动校验（P-09）。

待评审/待修正风险：

- 每个 `RouteAssetCas` 实例都会注册一个 shutdown hook，并创建一个 flusher 线程。单人游戏反复进出世界时会累积，`close()` 需要移除 hook（`Runtime.removeShutdownHook`）；
- 约 12 万条 entry 时，每次刷盘会序列化一个几 MB 的 JSON。可接受，但要计入 `cas.verified_index.flush.duration`；
- key 是绝对路径。目录迁移后索引会全部 miss，退回完整校验，属于安全方向的失败；
- mtime 精度按毫秒截断。个别文件系统上如果拷贝后保留了 mtime、但内容被替换且 size 相同，会被误信任。这与原内存模型同级风险；servlet 对外服务路径保持现有校验。

### 6.7 generation 结果复用与周期刷新推迟（已实现，r1 未登记）

- `renderedIndex`：记录已进入 CAS、但尚未被任何已发布 manifest 引用的渲染结果。generation 被取代时，`harvestRendered()` 收集已完成的 future；下一轮优先复用这些结果，被 cancel 的 job 丢弃；
- 周期刷新推迟：coordinator 忙（`coordinatorScheduled || pending != null`）时，60 s 周期刷新不发起新请求，只记一次 `periodic_refresh_deferred` 日志，避免“发布前被取代 → 无 HEAD → 全量重渲”的活锁；
- `RouteAssetRepository`：按 revision 缓存解码后的 manifest。revision 就是 manifest 的内容 hash，所以缓存不会过期。

### 6.8 稳态增量刷新（计划，Phase C）

问题：即使没有任何数据变化，每 60 s 仍会执行全量 `LIST_DATA` + `enumerateFixed` + 全部 dependency fingerprint（2.4 节）。

目标语义：

- 由数据变更事件驱动（station/route/platform/configured sign 变化，已有 `configuredSignsChanged` 入口），标记 dirty world 和受影响的 key；
- 周期 poll 保留为兜底，但只在“距上次 dirty 驱动刷新超过 N 分钟”或检测到 core 数据 revision 变化时才执行全量；
- 需要确认 MTR core 是否暴露数据 revision/变更计数；如果没有，第一步先做“全量 fingerprint 结果未变化 → 跳过 generate 的后续阶段”，并测量 enumerate 本身的成本；
- 验收：P-11。

### 6.9 Overload governor（现状与决策）

现状：`RouteAssetOverloadGovernor` 已加入工作树，但**没有任何调用方**。`shouldDeferPeriodic()` 中 MSPT 判断之后的分支不可达；`triage()` 会从服务端进程直接向外部 API 发 HTTP 请求。

决策：

- 生产路径只使用 6.4 的确定性 tick 延迟门控和 6.7 的 coordinator-busy 推迟；
- 服务端进程内不调用外部模型 API，避免新增网络依赖、密钥暴露面和阻塞；
- Jev 分诊保留为离线运维工具（`server-ops/jev-triage.py`），输入为导出的指标快照；
- `RouteAssetOverloadGovernor.java` 不随本规格提交：要么删除，要么移入 `server-ops/` 作为参考。

### 6.10 `RailTick1Mixin`（工作树已注册，发布阻断）

现状（已核对）：

- `fabric/src/main/resources/mtr.mixins.json` 与 `forge/src/main/resources/mtr.mixins.json` 的 `"mixins"` 中新增了 `"RailTick1Mixin"`（未提交修改）；
- 类文件位于 `fabric/src/main/java/org/mtr/mixin/RailTick1Mixin.java` 和 `forge/...` 同路径，两份内容相同；
- **该目录被 `.gitignore:36`（`**/org/mtr/mixin/`）忽略**。它是 `BuildTools` 在 `setupFiles` 时生成 mixin 的输出目录；
- 后果：一旦提交 `mtr.mixins.json`，干净 checkout 构建出的 jar 会注册一个不存在的 mixin。配置里 `"required": true`，启动时会直接失败，而且服务端和客户端都会受影响。

作用：`Rail.tick1` 由 core 以 10 ms 周期对每条 rail 调用（每秒 100 次/rail），原实现每次复制两棵 AVL 树。mixin 改成交换引用 + clear，并且没有 client 时跳过 `needsUpdate` 计算。这项改动直接降低 E5-2670 上模拟线程的空载成本，是本工作树里**唯一**可能直接改善 TPS 的改动。

决策与要求：

1. 位置：把类移到受版本控制的 `fabric/src/main/java/org/mtr/mod/mixin/RailTick1Mixin.java`，保持 `package org.mtr.mixin;`，与已跟踪的 `ClientChunkLightUpdateMixin` 同一惯例；Forge 通过 `forge/build.gradle` 复制 `org/mtr/mod` 自动获得。删除两个被忽略目录中的手写副本，避免与生成物混淆；
2. 行为等价证明（必须写成测试，不能只写在注释里）：
   - 对同一组 blocked-vehicle 输入序列，原实现与 mixin 实现执行 N 次 tick 后，四个 map 的内容和迭代顺序一致；
   - `simulator.clients` 为空时不调用 `client.update`；不为空时，调用的对象集合和 `needsUpdate` 参数与原实现一致；
3. 上游兼容：注入点是 `tick1(Lorg/mtr/core/simulation/Simulator;)V`，并且 `remap = false`。core 版本升级时如果签名变了，`defaultRequire: 1` 会让启动失败。发布说明必须写明绑定的 core 版本；
4. 验收：环境 E 上对比开关该 mixin 的模拟线程 CPU 占用和 TPS（P-08 同一流程），列车行为录屏抽检（信号闭塞、发车、停站）无差异；
5. 如果不能在本轮完成 1～4，则从两个 `mtr.mixins.json` 中移除注册，不随本轮提交。

### 6.11 运维诊断入口（“好用”）

新增 `/mtr routeassets stats`（需要 OP 权限等级 >= 2），输出一屏纯文本，内容来自第 8 节指标的当前快照：

```text
[route-assets] threads effective=2 (explicit; logical=20 physical=10 auto=4)
[route-assets] gate max_tick_millis=55 tick_ewma=50.4ms waits=12 forced=0
[route-assets] generation state=idle last=rev:3f2a… took=41.2s rendered=318 reused=118578 failed=0
[route-assets] queue depth=0/32 caller_runs=0 periodic_deferred=3
[route-assets] cas verify mem=118896 persisted=0 full=0 index_entries=118896
[route-assets] raster cache entries=812 pixels=9.4M/16.8M hit=93.1%
```

- 只读，不触发 generation；
- 在命令线程直接读取原子计数器，不加锁、不阻塞 tick；
- 同一份快照每次 generation 结束时写一行 `event=generation_summary` 日志，方便无权限的运维从日志排查。

`/mtr routeassets refresh`（OP >= 3）：手动触发一次 `requestRefresh(server, "operator")`，并复用 6.7 的 coordinator-busy 保护：生成进行中时只回复“已在生成中”，不打断当前生成。

## 7. 配置合同

### 7.1 Server

```text
routeTextureGenerationThreads = 0
```

语义：

- `0`：自动（6.4 的物理核公式，上限 4）；
- `1..8`：显式 worker 数；
- 其他值：读取时 clamp 到安全范围。

```text
routeTextureGenerationMaxTickMillis = 55    // 新增，r2
```

- `0`：关闭门控；
- 阶段 1：有效范围 `51..1000`，含义是“tick 间隔 EWMA 超过该值时 worker 暂缓开始新 job”。`1..50` 在阶段 1 无法测得，按 51 处理，并在启动日志 warn 一次；负数和 > 1000 的值 clamp；
- 阶段 2（真实 MSPT mixin 启用后）：有效范围扩为 `1..1000`，含义改为 MSPT EWMA；
- 默认值 55：约等于 TPS 18 时开始让路。E5-2670 上可按基准降到 52；
- 按 7.2 的要求写入 `buildSrc/src/main/resources/schema/config/server.json`，经 `:fabric:setupFiles` 生成 `ServerSchema`，并在 `Server.java` 提供 `getRouteTextureGenerationMaxTickMillis()`（完成 clamp），补齐默认值和越界测试。

E5-2670 v2 部署配置：

```text
routeTextureGenerationThreads = 2            // 灰度起点，按 P-08 逐步调到 3/4
routeTextureGenerationMaxTickMillis = 55
```

启动日志必须输出一行完整的生效配置，方便运维一眼确认：

```text
route_texture side=server event=start logical=20 physical=10 auto=4 effective=2 source=explicit max_tick_millis=55 gate=interval
```

### 7.2 Client

客户端现有 route-texture 开关、缓存容量、启动超时和下载并发配置必须继续提供安全边界。任何新增配置都必须：

- 写入 schema；
- 通过 `:fabric:setupFiles` 生成 wrapper；
- 有默认值测试；
- 有越界测试；
- 同步 Forge 行为。

## 8. 可观测性

建议增加或确认以下指标：

### Client

- `mesh.prewarm.scan.count`
- `mesh.prewarm.scan.duration`
- `mesh.upload.count`
- `mesh.upload.bytes`
- `mesh.upload.queue`
- `raster.cache.hit`
- `raster.cache.miss`
- `raster.cache.eviction`
- `raster.cache.pixels`
- `gpu.cache.hit`
- `gpu.cache.miss`
- `gpu.upload.duration`
- `fallback.local_generation.count`

### Server

- `route_generation.requested`
- `route_generation.coalesced`
- `route_generation.completed`
- `route_generation.cancelled`
- `route_generation.failed`
- `route_generation.queue_depth`
- `route_generation.queue_rejected_or_caller_runs`
- `route_generation.duration`
- `route_publication.revision`
- `route_publication.bytes`
- `route_publication.failure`
- `route_generation.tick_gate.wait`（worker 因门控等待的次数和总时长）
- `route_generation.tick_gate.forced`（等满 10 s 被强制放行的次数；持续增长说明阈值过低或服务器本身已过载）
- `route_generation.tick_interval_ewma`（generation 进行中的采样值）
- `route_generation.periodic_deferred`
- `route_generation.reused_from_rendered_index`
- `cas.verify.memory_hit`
- `cas.verify.persisted_hit`
- `cas.verify.full`（完整 sha256 + ImageIO 校验次数与耗时）
- `cas.verified_index.flush.duration`
- `cas.verified_index.entries`
- `worker.threads.logical / physical / effective`（启动时一次）

所有指标都必须有上限或采样策略，不能因为观测本身造成内存增长。

## 9. 测试计划

### 9.1 单元测试

- `RouteSignConfigScreen`/model 保存值初始化测试。
- `DestinationSignConfigScreen`/model 保存值初始化测试。
- empty string 与 suggestion 的区别测试。
- `RouteAssetTextRasterizerTest`
  - 相同 key 命中；
  - 不同语言不命中；
  - 不同字体/尺寸不命中；
  - 超过 entry 上限淘汰；
  - 单条超过 `MAX_ENTRY_PIXELS` 不入缓存；
  - 像素总量超过 `MAX_TOTAL_CACHE_PIXELS` 时淘汰最旧条目，`totalPixels` 始终 <= 预算；
  - 并发调用不产生损坏结果。
- `DefaultRailMeshCache` fake clock 测试：
  - 扫描返回 EXHAUSTED 后，1 秒内不重复扫描；
  - 1 秒后允许再次扫描；
  - 扫描返回 CAPPED（有剩余候选）时，下一帧继续扫描（P-12 回归保护）；
  - `clear()` 重置时间窗口。
- `RouteAssetServerManagerTest`
  - 自动 worker 数量：注入 `(logical, physical)`，覆盖 (4,2)→1、(8,4)→1、(20,10)→4、(40,20)→4、解析失败回退到 `logical/2`；
  - explicit 1/8 边界；
  - queue 有界；
  - latest-wins；
  - queue 满时不丢失最终 generation；
  - generation 被取代后，已完成 job 进入 `renderedIndex`，下一轮不重渲；cancelled job 不进入；
  - coordinator 忙时周期刷新被推迟，不产生新 generation；
  - tick 延迟门控（`TickLagGateTest`，注入 fake clock，不依赖 MinecraftServer）：
    - 连续 50 ms 间隔时 EWMA 收敛到约 50 ms，门控放行；
    - 连续 80 ms 间隔时 `awaitHealthy()` 阻塞，间隔恢复后在 250 ms 粒度内放行；
    - 单次 > 5 s 的间隔（autosave）不计入 EWMA；
    - 等满 10 s 强制放行一次，并计数 `forced`；
    - 等待中 generation 变 stale 或 manager 关闭时立即返回；
    - 阈值 `0` 时永不等待；`1..50` 按 51 处理。
- `RouteAssetCasTest`（verified-index）
  - put → flush → 新实例加载 → `find()` 走 persisted hit，不调用完整校验；
  - 文件 size 或 mtime 变化 → persisted miss → 完整校验；
  - 对象被 GC 删除后，索引条目被移除；
  - 索引文件损坏或截断 → 忽略索引、全部完整校验，不抛异常；
  - `close()` 后不遗留 flusher 线程和 shutdown hook。
- canonical key 测试：
  - custom header 改变会改变 key；
  - header 归一化规则稳定；
  - 空 header 的兼容行为稳定。

### 9.2 集成测试

- `:fabric:test` 全量通过。
- route asset manifest 原子发布和回读。
- server 生成失败后 client fallback。
- HTTP 下载中断后使用旧缓存。
- server restart 后 client 重新协商。
- Fabric/Forge 生成结果的 hash 或像素摘要一致。

### 9.3 真实运行验收

必须在隔离测试服执行，不以编译成功替代：

#### 功能流程

1. 放置/选择线路标识；
2. 使用 `mtr:brush` 打开；
3. 填写自定义展示字样；
4. 按 `ESC`；
5. 再次使用 `mtr:brush`；
6. 验证文字仍在；
7. 重复 100 次；
8. 重连、重新进入世界、服务端重启各一次。

#### 性能流程

至少覆盖：

| 环境 | CPU | GPU | worker |
|---|---|---|---|
| A | 2 logical CPU | integrated/无独显 | auto/1 |
| B | 4 logical CPU | integrated/无独显 | auto/2 |
| C | 8+ logical CPU | NVIDIA | auto/4/8 |
| D | 8+ logical CPU | NVIDIA | route asset offload disabled |
| E | E5-2670 v2（20/40 logical，服务端） | — | off / 1 / 2 / 3 / 4 / auto |

环境 E 的专门流程：

1. 以 `offload disabled` 或 generation 空闲状态采集 30 min MSPT 基线；
2. 每档 worker 分别执行：冷重启（有 verified-index）、冷重启（删除 verified-index）、稳态 30 min、批量修改线路触发 generation；
3. 记录 MSPT p50/p95/p99、TPS、GC pause、generation 墙钟、`cas.verify.*`、`tick_gate.wait/forced`；
4. 选出满足 P-08 的最大 worker 数作为生产值。

每组记录：

- 平均 FPS、1% low、0.1% low；
- frame time p50/p95/p99；
- Minecraft MSPT；
- client/server CPU；
- JVM heap、GC pause；
- route asset queue depth；
- raster cache hit ratio；
- GPU upload count/bytes/time；
- fallback 次数；
- 是否出现卡顿、黑纹理、旧纹理覆盖新纹理。

可使用 JFR、游戏内 profiler 或项目已有 benchmark 工具；若安装了 `spark`，可作为辅助，但不能只以单一工具结论。

## 10. 当前工作树已实现部分

以下改动已经在当前工作树完成，属于本规格的第一版实现候选：

- `RouteSignConfigScreen` 使用真实文本初始化；
- `DestinationSignConfigScreen` 使用真实文本初始化；
- `DefaultRailMeshCache` 预热扫描节流；
- `RouteAssetTextRasterizer` 有界 LRU；
- server generation threads 默认 `0 (auto)`；
- 自动 worker 数量和上限；
- 有界 `ThreadPoolExecutor` 队列；
- route asset 配置文档；
- Fabric 配置和 route asset 测试更新；
- Forge 源码镜像同步；
- （r2 补登记）`RouteAssetCas` 持久化 verified-index（6.6）；
- （r2 补登记）`renderedIndex` + `harvestRendered()`，以及 coordinator 忙时推迟周期刷新（6.7）；
- （r2 补登记）`RouteAssetRepository` manifest 解码缓存（6.7）；
- （r2 补登记）`RouteAssetCanonicalKeyFactory` custom header 进入 key 及对应测试。

### 10.1 r2 评审发现的已知缺陷（提交前必须处理）

| ID | 位置 | 缺陷 | 处理 |
|---|---|---|---|
| D-01 | `DefaultRailMeshCache.java` 预热节流 | 无条件每秒一次，预热吞吐降为约 1/60 | **已关闭（未提交；execution log T-02）**：仅 EXHAUSTED 冷却，CAPPED 下一帧继续，移动 16 格破冷却 |
| D-02 | `RouteAssetTextRasterizer.AwtRasterizer` | 没有像素总量预算，最坏约 256 MB 堆 | **已关闭（未提交；execution log T-03）**：entry/单条/总像素预算及原子命中计数 |
| D-03 | `RouteAssetServerManager.recommendedGenerationThreads()` | 按逻辑 CPU 计算，E5-2670 上 auto = 8 | **已关闭（未提交；execution log T-04）**：物理核公式、1..8 显式边界、worker 预启动和启动拓扑日志 |
| D-04 | `RouteAssetCas` 构造函数 | 每个实例注册 shutdown hook，`close()` 不移除 | **已关闭（未提交；execution log T-05）**：flush/remove-hook/stop flusher，Repository/Manager close 委托 |
| D-05 | `RouteAssetOverloadGovernor.java` | 未接入、含不可达分支、服务端直连外部 API | **已关闭（未提交；execution log T-06）**：删除生产路径并标注 Jev 方案未采用 |
| D-06 | worker 优先级 | `MIN_PRIORITY` 在 Linux 默认无效，文档却宣称低优先级 | **已关闭（未提交；execution log T-11）**：文档改为 JVM hint，并补 OS runbook |
| D-07 | `RailTick1Mixin` + 两个 `mtr.mixins.json` | 类文件位于被 git 忽略的生成目录，提交后干净构建启动即失败 | **已关闭（未提交；execution log T-01）**：迁移到 tracked source 并通过等价测试 |
| D-08 | 本规格 r1 性能目标 P-01 | “最多每秒一次”与 P-12 冲突 | **已关闭（未提交；execution log T-02）**：稳态无候选扫描最多每秒一次 |

**阻断级别**：D-07 为 P0（启动失败）；D-01、D-02、D-03 为 P1（直接违反性能/内存目标）；D-04、D-05、D-06、D-08 为 P2。

当前工作树仍包含其他未提交的 route asset/CAS/协议相关修改以及未跟踪文件。评审和后续提交必须保持这些改动的边界，不得用 reset、stash 或大范围覆盖清理无关工作。

## 11. 已完成的本地验证

已通过：

```powershell
./gradlew --no-daemon :fabric:setupFiles :fabric:test `
  --tests "org.mtr.mod.config.RouteAssetConfigTest" `
  --tests "org.mtr.mod.route.RouteAssetTextRasterizerTest" `
  --tests "org.mtr.mod.route.RouteAssetServerManagerTest.threadsAreBoundedNamedDaemonAndLowPriority"

./gradlew --no-daemon :fabric:test
./gradlew --no-daemon :fabric:compileJava :fabric:compileTestJava
./gradlew --no-daemon :fabric:build
git diff --check
```

构建产物：

```text
fabric/build/libs/fabric-4.0.5.jar
size: 86,913,427 bytes
SHA-256:
89DE970330EEDCBBA01664D1C301F36EA76891351A5BE6E51EF1212478EF5452
```

本轮 r2 实现后的新证据（不覆盖上面的历史 r1 记录）：

```text
command: .\gradlew.bat --no-daemon :fabric:setupFiles :fabric:build
result: BUILD SUCCESSFUL
artifact: fabric/build/libs/fabric-4.0.5.jar
size: 86,926,099 bytes
SHA-256: A30DC3433B5B7B73E3D2F808F868469401BC38757626DA626DFC8247A1920480
zip testzip: None
jar contains: org/mtr/mixin/RailTick1Mixin.class, OriginCircuitBreaker.class, CpuTopology.class, TickLagGate.class
```

边界：

- `:forge:setupFiles` 已完成并复制 Fabric 新源；`:forge:compileJava` 已启动但在 ForgeGradle MCP `ListLibrariesFunction` 下载阶段长期阻塞，本轮中止，因此不能宣称 Forge 构建通过。
- 尚未进行真实 Minecraft 二次 `mtr:brush` 验收。
- 尚未取得新的 FPS/MSPT/CPU 运行时基准。
- 尚未部署到线上，也没有 commit/push。
- 本节保留的是先前 r1 构建证据；r2 修正后的新构建、hash、干净 clone 和真实服证据统一追加到 execution log，不覆盖历史记录。

## 12. 技术调研与 Jev 评审输入

已通过本地代理 `http://127.0.0.1:2080` 调研相关技术资料，并使用 `typesafe-ai` 的 `jev-1.13.0` 对方案做结构化判断。

Jev 结果摘要：

```text
overall plan fit: partial_fit
persistence fix confidence: 0.73
low-CPU direction confidence: 0.66
server parallelism score: 1.92 / 3
parallelism “good balance” probability: 0.92
most important missing guard: runtime benchmark
```

解释：

- UI 持久化修复方向可信；
- CPU 优化方向合理，但不保证任何硬件都获得同等收益；
- “保留两个逻辑 CPU + 最多 8 个 worker”是保守且合理的初始策略；
- 运行时 benchmark 是当前最大缺口。

### 12.1 实施后 Jev 复评（2026-09-24）

本轮把已实现保护、当前测试证据和未完成边界重新提交给 Jev：

```text
model: jev-1.13.0
plan_fit: partial_fit (confidence 0.94; probability 0.96)
benchmark_gate: 0.90
next_step: clean_build (confidence 0.73; probability 0.82)
```

结论：架构方向可以继续，但不能把 Fabric 单元测试或编译结果当作 FPS/MSPT 完成证明；下一门禁是干净构建/启动/mixin 加载，再进行 E5-2670、纯 CPU 和 NVIDIA 运行基准。

## 13. 专家评审问题

请专家重点回答以下问题：

1. `routeTextureGenerationThreads = max(1, min(8, cores - 2))` 是否适合目标服务器？是否应按物理核心、逻辑核心或 tick MSPT 动态调整？
2. 队列满时使用 `CallerRunsPolicy` 是否优于拒绝、丢弃旧任务或显式 overload governor？
3. `DefaultRailMeshCache` 每秒一次的预热扫描是否足够？是否应升级为空间索引？
4. raster LRU 的 `1024 entries / 262144 pixels` 是否合理？应按字节、像素还是显存成本计费？
5. client fallback 是否需要更强的熔断/冷却，避免 server asset 不可用时重复尝试？
6. 是否需要把 route asset generation 与 Minecraft server tick 完全隔离到独立 executor/process？
7. 目标是单节点高可用，还是需要多节点/跨服务器 asset origin failover？
8. 是否允许引入 persistent-mapped buffer、indirect draw 或其他新渲染技术？如果允许，要求什么同步和硬件兼容验收？
9. P-04/P-05 的帧时间门槛是否应按低端 CPU、中端 NVIDIA、服务器视距和线路数量分层？
10. 是否需要新增 `/mtr route-assets stats` 或 debug overlay 作为现场诊断入口？

### 13.1 r2 建议答案（供专家确认或推翻）

| 问题 | 建议 |
|---|---|
| 1 | 按物理核计算，auto 上限 4；E5-2670 显式从 2 起步；另加 tick 延迟门控（6.4，阶段 2 再升级为真实 MSPT） |
| 2 | 保留 `CallerRunsPolicy` + 有界队列；过载保护由“开始 job 前的 tick 延迟门控”承担，不丢弃任务 |
| 3 | 每秒一次足够，但只在扫描无果时冷却（6.2）；只有 profile 显示 EXHAUSTED 扫描仍 > 0.5 ms 时才升级为空间索引 |
| 4 | 按像素（= 堆字节）计费，总预算 16 MB；显存由 GPU LRU 单独计费（6.3） |
| 5 | 需要：server asset 连续失败时指数退避，上限 5 min，退避期间直接走本地生成 |
| 6 | 已在独立 executor；不拆独立进程。隔离不足的部分用 OS 级 nice/cgroup/taskset 解决（6.4） |
| 7 | 单节点高可用；不做跨服务器 origin failover |
| 8 | 本阶段不允许 |
| 9 | 分层，见 4.2 |
| 10 | 需要 `/mtr route-assets stats`（仅 OP），输出第 8 节指标快照；overlay 延后 |

## 14. 实施顺序与门禁

### Phase A：评审冻结

- [ ] 专家确认功能目标和性能门槛。
- [ ] 专家确认单节点高可用边界。
- [ ] 专家确认 worker、队列和缓存上限。
- [ ] 专家确认是否允许后续 GPU API 扩展。

### Phase B：回归补强

- [ ] 增加两个 screen/model 的重开回归测试。
- [x] 增加 raster LRU 和 prewarm fake-clock 测试。
- [x] 增加 canonical key + custom header 测试。
- [x] 增加 queue/latest-wins 回归覆盖（queue-full 独立压力测试仍待真实环境）。
- [x] 修正 D-01～D-08（10.1），每项附对应测试；按附录 A 的任务顺序执行，D-07 最先做。
- [x] 增加 verified-index 与 renderedIndex 回归覆盖；periodic defer 有计数/实现，专用 fake-clock 测试仍待补。
- [x] 实现 `routeTextureGenerationMaxTickMillis` 配置与 tick 延迟门控（6.4 阶段 1）。

### Phase C：观测和基准

- [ ] 接入客户端和服务端指标。
- [ ] 固定至少三台代表性机器。
- [ ] 采集 baseline。
- [ ] 采集优化后数据。
- [ ] 对比 FPS/MSPT/CPU/GC/queue/cache。
- [ ] 在环境 E（E5-2670 v2）执行 9.3 的专门流程，确定生产 worker 数。
- [ ] 客户端 spark/JFR profile，确认 route 子系统在帧时间中的占比，再决定是否继续投入客户端优化。
- [ ] 实现 6.8 增量刷新第一步，并测量 P-11。

### Phase D：灰度

- [ ] 先在单个隔离 server/client 启用。
- [ ] 使用 `routeTextureGenerationThreads=1` 观察稳定性。
- [ ] 再切换 `2`、`3`、`4`；E5-2670 上不先上 `auto`，确认 auto 结果与实测最优一致后才切换。
- [ ] 执行 OS 级降级（renice/cgroup/taskset 其一），对比开启前后的 MSPT。
- [ ] 观察至少一个完整运行周期。
- [ ] 出现队列增长、纹理错误或 tick 抖动时立即回滚。

### Phase E：提交与发布

- [ ] 只提交本规格范围内的文件。
- [ ] 在**干净 clone**（不含被 git 忽略的文件）中执行 `setupFiles` + `build`，并启动一次专用服务端，确认所有已注册 mixin 都能加载（防 D-07 这一类问题）。
- [ ] 保留其他 dirty/untracked 工作。
- [ ] 重新运行 Fabric 全量测试和 build。
- [ ] 完成 Forge 构建或明确记录 blocker。
- [ ] 备份并记录 jar hash。
- [ ] 部署后单独验证“文件已上传”和“实际加载运行”。
- [ ] 未经明确授权不 push、不修改线上版本。

## 15. 回滚方案

### 代码回滚

- 恢复到部署前 jar；
- 不删除 client/server 的旧 CAS；
- 保留 manifest/revision，避免回滚后引用不存在的文件；
- 检查日志中是否仍有 generation、GPU upload 或 UI 更新异常。

### 配置回滚

```text
routeTextureGenerationThreads = 1
routeTextureGenerationMaxTickMillis = 51    // 一旦跟不上 20 TPS 就让出给主线程
```

如果怀疑是 verified-index 导致的问题：停服后删除 `v{n}/verified-index.json`，下次启动会退回完整校验（慢但安全）。

如果仍有压力：

- 暂时关闭 server route texture offload；
- client 继续使用本地 generator；
- 保留指标以便分析；
- 不通过反复重启缓解队列问题。

### 数据安全

- 发布目录和 manifest 必须 backup-first；
- 只原子替换新 revision；
- 旧 revision 在确认新 revision 稳定前不得立即清理；
- cache 清理必须按 hash 和保留策略执行。

## 16. 完成定义

只有满足以下全部条件，才能称为“完成”：

1. 两个 `mtr:brush` 自定义文本重开回归测试通过；
2. Fabric 全量测试和构建通过；
3. Forge 构建通过，或明确将 Forge 支持标记为未完成；
4. CPU-only、NVIDIA、低/高 worker 配置均有真实运行数据；
5. 帧时间、MSPT、CPU、GC 没有超过门槛；
6. server asset 失败时 client fallback 可用；
7. queue、cache、generation failure 有指标；
8. 灰度运行无重启风暴、无旧纹理覆盖新纹理；
9. 具备可执行回滚步骤；
10. 发布 hash、加载日志和实际功能验收分开记录；
11. D-01～D-08 全部关闭；
12. E5-2670 v2 上 P-08、P-09 实测达标，并记录所选 worker 数和 OS 级降级方式；
13. 对外描述收益时区分“route 子系统 CPU·秒下降”和“TPS/FPS 变化”，不把前者表述为后者。


## 附录 A：Phase B 逐任务实施细则

执行规则：

- 每个任务单独提交，提交内只包含该任务的文件，其他 dirty/untracked 工作保持原样；
- 每个任务先写失败测试，再实现；
- 每个任务的验证命令都通过后才能进入下一个任务；
- 只改 Fabric 源码，Forge 通过 `setupFiles` 复制获得（资源文件除外）。

通用验证命令：

```powershell
./gradlew --no-daemon :fabric:setupFiles :fabric:test --tests "<本任务测试类>"
./gradlew --no-daemon :fabric:test
git diff --check
```

### T-01（D-07，P0）迁移 `RailTick1Mixin`

- 文件：
  - 新建 `fabric/src/main/java/org/mtr/mod/mixin/RailTick1Mixin.java`（内容来自被忽略目录中的副本，`package org.mtr.mixin;` 不变）；
  - 删除 `fabric/src/main/java/org/mtr/mixin/RailTick1Mixin.java` 和 `forge/src/main/java/org/mtr/mixin/RailTick1Mixin.java`（被忽略的手写副本）；
  - 保留两个 `mtr.mixins.json` 中的注册。
- 测试：`RailTick1EquivalenceTest`（6.10 第 2 条）。用 core 的 `Rail` 直接构造两份相同状态，一份走原 `tick1` 逻辑（在测试内复刻原实现作为参照），一份走 mixin 逻辑，比较四个 map 与 `client.update` 调用记录。
- 附加验证：`git ls-files fabric/src/main/java/org/mtr/mod/mixin` 能看到新文件；在干净 clone 中 `:fabric:build` 后，jar 内存在 `org/mtr/mixin/RailTick1Mixin.class`。
- 如果等价测试写不出来或不通过：从两个 `mtr.mixins.json` 删除注册，本任务改为“撤销”。

### T-02（D-01、D-08）预热节流语义修正

- 文件：`fabric/src/main/java/org/mtr/mod/render/DefaultRailMeshCache.java`。
- 改动：
  - 新增 `enum PrewarmScan { EXHAUSTED, CAPPED }`；
  - `prewarmNearbyRails()` 返回 `PrewarmScan`：上限早退返回 CAPPED，其余返回 EXHAUSTED；
  - 新增包级静态函数 `shouldPrewarm(...)`、`nextPrewarmNanos(...)`（6.2）；
  - 新增 `prewarmCameraX/Z` 两个字段，扫描时记录，`clear()` 时归零；
  - `PREWARM_INTERVAL_NANOS` 改为包级可见，并新增 `PREWARM_RESCAN_DISTANCE = 16`。
- 测试：`DefaultRailMeshCacheTest` 新增 4 个用例（9.1 中 DefaultRailMeshCache 的 fake clock 部分，外加 nanoTime 溢出边界）。
- 不改变：`MAX_PROACTIVE_OUTSTANDING`、上传预算、可见路径的即时 prepare。

### T-03（D-02）raster 缓存总像素预算

- 文件：`fabric/src/main/java/org/mtr/mod/route/RouteAssetTextRasterizer.java`。
- 改动：
  - `MAX_CACHE_PIXELS` 更名为 `MAX_ENTRY_PIXELS`；
  - 新增 `MAX_TOTAL_CACHE_PIXELS = 16_777_216`，以及 `long totalPixels`（由 `synchronized (cache)` 保护）；
  - 放弃 `removeEldestEntry` 回调，改为插入后显式 while 循环淘汰，同时维护 `totalPixels`；
  - 新增 hit/miss/eviction 的 `AtomicLong` 计数器，供 T-08 读取。
- 测试：`RouteAssetTextRasterizerTest` 新增：总像素超限淘汰、`totalPixels` 不变量、单条超限不入缓存、8 线程并发同 key 返回的像素一致。为避免依赖大字体渲染，测试通过包级构造函数注入较小的预算。

### T-04（D-03）按物理核计算自动线程数

- 文件：
  - 新增 `fabric/src/main/java/org/mtr/mod/route/CpuTopology.java`；
  - `RouteAssetServerManager.java`；
  - `Server.java`。
- 改动：
  - `CpuTopology.parsePhysicalCores(String procCpuinfo)`：统计不同 `(physical id, core id)` 对；字段缺失时返回 `OptionalInt.empty()`。`CpuTopology.detect()` 在非 Linux 或读取失败时回退到 `max(1, logical / 2)`；
  - `recommendedGenerationThreads(int logical, int physical)`：纯函数，实现 6.4 公式；原无参版本委托给它；
  - 构造完 `ThreadPoolExecutor` 后调用 `prestartAllCoreThreads()`，让 worker 线程在启动时就存在，附录 B 的 renice 才能一次到位；
  - 启动日志改为 7.1 的完整格式。
- 测试：`CpuTopologyTest`（单路 10C/20T、双路 2×10C/40T、容器中缺少 `physical id`、空文本）；`RouteAssetServerManagerTest` 中的 9.1 自动线程表。

### T-05（D-04）CAS 生命周期

- 文件：`RouteAssetCas.java`、`RouteAssetRepository.java`、`RouteAssetServerManager.java`。
- 改动：
  - 构造时把 shutdown hook 线程保存为字段；`close()` 先 flush，再 `removeShutdownHook`（JVM 已在关闭中时捕获 `IllegalStateException`），最后停止 flusher，并保证可以重复调用；
  - `RouteAssetRepository` 新增 `close()` 委托给 CAS；
  - `RouteAssetServerManager.close()` 在 worker 结束后调用 `repository.close()`。
- 测试：`RouteAssetCasTest` 覆盖 9.1 中 verified-index 的 5 个用例；重复 `close()` 不抛异常；构造 → 关闭 100 次后，名为 `mtr-route-verified-index-flusher` 的存活线程数为 0。

### T-06（D-05）移除 governor

- 文件：删除 `fabric/src/main/java/org/mtr/mod/route/RouteAssetOverloadGovernor.java`；`docs/jev-overload-governor.md` 顶部加注“生产未采用，见 spec 6.9”。
- 验证：全仓搜索 `RouteAssetOverloadGovernor` 结果为 0；全量测试通过。

### T-07 tick 延迟门控与配置

- 文件：
  - 新增 `fabric/src/main/java/org/mtr/mod/route/TickLagGate.java`；
  - `RouteAssetServerManager.java`（`tick()` 喂数据；render job 开始前调用 `awaitHealthy`）；
  - `buildSrc/src/main/resources/schema/config/server.json`；
  - `Server.java`；
  - `RouteAssetConfigTest.java`。
- 改动：按 6.4 阶段 1 和 7.1 实现。`TickLagGate` 构造时注入 `LongSupplier nanoClock` 和 `Sleeper`，保证测试不真实 sleep。
- 测试：`TickLagGateTest`（9.1 中的 6 个用例）；`RouteAssetConfigTest` 覆盖默认值 55、`0`、`30→51`、`-1→0`、`5000→1000`。

### T-08 指标与运维命令

- 文件：`RouteAssetMetrics.java`（新增第 8 节中服务端缺少的计数器）、`RouteAssetCas.java`（verify 三类计数）、`Init.java`（在已有的 `REGISTRY.registerCommand("mtr", ...)` 下注册 `routeassets stats|refresh`）。
- 约束：所有指标都用 `AtomicLong` 或 `volatile` 快照，不保存逐事件历史（第 8 节“观测本身不能造成内存增长”）。
- 测试：`RouteAssetMetricsTest` 和 `RouteAssetServerManagerTest.statsSnapshotContainsBoundedOperationalSections` 验证计数器及 stats 分区；命令注册做编译级验证，并在环境 E 上手动验收。

### T-09 客户端 origin 熔断

- 文件：新增 `fabric/src/main/java/org/mtr/mod/client/asset/OriginCircuitBreaker.java`；修改 `ClientRouteAssetDownloader.java`，在 HTTP 请求前查询熔断状态。熔断打开时直接走 packet fallback，再走本地生成。
- 测试：`OriginCircuitBreakerTest`（注入 fake clock）：3 次失败后打开；退避 5→10→20 s，上限 300 s；抖动在 ±20% 内；half-open 只放行 1 个请求；404 不计入失败；`onRevisionNotice()` 立即进入 half-open。

### T-10（Phase C）增量刷新第一步

- 先测量：在 `generate()` 中为 enumerate、fingerprint、CAS 复用判断、render、publish 分别计时，并写入 `generation_summary`；
- 第一步实现：如果本轮全部 dependency fingerprint 与上次已发布的完全相同，并且没有 configured sign 变化，就在 enumerate 之后直接结束，不进入 render 和 publish 阶段；
- 第二步（另行评审）：接入 core 数据 revision 或变更事件，彻底省掉周期性全量 `LIST_DATA`。

### T-11 文档

- `docs/route-texture-assets.md`：更新配置表（两项配置的语义和范围）；更正“低优先级 worker”的描述；链接附录 B。
- 本 spec：每完成一项，在 10.1 表格中标注“已关闭 + commit hash”。

## 附录 B：E5-2670 v2 部署与灰度 runbook

### B.1 部署前确认

```bash
lscpu | grep -E 'Model name|Socket|Core|Thread|NUMA'   # 确认单路/双路、物理核数
nproc                                                   # 确认容器是否限制了 CPU
java -XX:+PrintFlagsFinal -version | grep -E 'ParallelGCThreads|ConcGCThreads'
```

- 备份当前 jar（记录 SHA-256）和 `config/mtr` 下的 server 配置；
- 确认 `world/mtr/<route-asset 输出目录>/v{n}/` 可写。`verified-index.json` 第一次启动后才会生成，所以第一次启动仍是完整校验（约 6 分钟），第二次重启起才能验证 P-09。

### B.2 配置

```text
routeTextureGenerationThreads = 2
routeTextureGenerationMaxTickMillis = 55
```

### B.3 启动后验证（区分“文件已上传”和“实际加载运行”）

1. `latest.log` 中存在 `route_texture side=server event=start ... effective=2 ... max_tick_millis=55 gate=interval`；
2. 如果 T-01 已合入，日志中没有 mixin apply 失败；
3. `/mtr routeassets stats` 能输出 6.11 的各行；
4. 第二次重启后，`cas verify` 行的 `persisted` 约等于对象总数，`full` 接近 0。

### B.4 OS 级降级（任选其一；不需要 root 的方式优先）

提高自身线程的 nice 值不需要 root。Linux 的 `comm` 只保留线程名前 15 个字符，所以匹配前缀 `mtr-route-asset`，coordinator 和 worker 都会命中，这正是期望的效果：

```bash
PID=$(pgrep -f 'fabric-server|minecraft_server|server.jar' | head -1)
for t in /proc/$PID/task/*; do
  if grep -q '^mtr-route-asset\|^mtr-route-verif' "$t/comm" 2>/dev/null; then
    renice -n 10 -p "$(basename "$t")" >/dev/null
  fi
done
```

- T-04 的 `prestartAllCoreThreads()` 保证 worker 在启动后就存在，只需执行一次；如果 T-04 还没合入，就用 cron 每分钟执行一次；
- 双路机器可以改用 `taskset -p -c <另一 NUMA 节点的核> <tid>`，把 worker 绑到主线程所在节点之外；
- Multicraft 面板环境如果拿不到 shell：只调配置（线程数和门控），不做 OS 级降级，并在记录中注明。

### B.5 灰度步骤与观测

| 步骤 | 配置 | 观测时长 | 通过条件 |
|---|---|---|---|
| 1 | threads=1 | 1 次冷启动 + 30 min | 无异常日志；MSPT p95 不超过基线 +5 ms |
| 2 | threads=2（+renice） | 1 次冷启动 + 1 次热启动 + 30 min | P-08、P-09 |
| 3 | threads=3 | 同上 | P-08；对比 generation 墙钟收益 |
| 4 | threads=4 | 同上 | P-08；收益 < 15% 时退回 3 |

测量工具：`/spark tps`、`/spark health`、`/spark profiler start --thread * --timeout 300`，每一步各保存一份报告；另外采集 `/mtr routeassets stats` 的输出。

### B.6 立即回滚的触发条件

满足任一条即回滚：

- MSPT p95 超过基线 +5 ms，并且持续 10 min；
- `tick_gate.forced` 每分钟增长 > 6 次（门控长期被强制放行，说明服务器本身已过载）；
- 队列深度持续等于上限超过 5 min；
- 出现黑纹理、旧纹理覆盖新纹理、mixin 或 CAS 相关异常；
- 玩家反馈列车行为异常（T-01 相关）。

回滚操作按第 15 节执行：先调配置；无效再换回备份 jar。不要通过反复重启来缓解问题。


### r2 Final local build supplement (2026-09-24)

- `:fabric:setupFiles :fabric:build`: `BUILD SUCCESSFUL`; the full `:fabric:test` suite passed.
- Artifact `fabric/build/libs/fabric-4.0.5.jar`: 86,926,099 bytes, SHA-256 `A30DC3433B5B7B73E3D2F808F868469401BC38757626DA626DFC8247A1920480`, `zipfile.testzip() = None`.
- `git diff --check`: PASS.
- This proves the current worktree Fabric compile, test, and jar integrity only. Real Minecraft/CPU-only/NVIDIA runtime data, clean-clone startup, and full Forge compilation remain pending acceptance.


### Review remediation and target deployment (2026-09-24)

The implementation review at `docs/superpowers/plans/2026-09-25-mtr-route-texture-offload-implementation-review.md` was applied after the first Fabric build. R-01 through R-07 are now addressed in the worktree: tracked `RailTick1Logic` equivalence surface, circuit-breaker abandonment and jitter, mirror-epoch periodic no-op, 10-cycle CAS verification, explicit-thread warning, render-distance prewarm invalidation, weak rasterizer stats registry, and tick EWMA reset.

Post-remediation evidence:

- full Fabric test: `BUILD SUCCESSFUL`
- Fabric build: `BUILD SUCCESSFUL`
- jar: `fabric/build/libs/fabric-4.0.5.jar`
- jar size: `86,930,507 bytes`
- SHA-256: `92BD6515296FB4DD8D25BACAB8A73A4A8A25116AAE5692D2BF0364C95EAF7922`
- `zipfile.testzip()`: `None`
- `git diff --check`: PASS

Correct target deployment was performed to `172.21.255.103` after a backup. The target is an E5-2670 v2 VM exposing 16 CPUs. The old mod jar was backed up, the new jar was atomically installed at the requested `server1/mods` filename, and `config/mtr.json` was conservatively changed from `routeTextureGenerationThreads: 8` to `2`. No restart was performed, so runtime loading and CPU/MSPT/FPS acceptance remain separate pending evidence.


### Final artifact redeploy evidence (2026-09-24)

- Final full Fabric build: `BUILD SUCCESSFUL`.
- Final jar: `fabric/build/libs/fabric-4.0.5.jar`, `86,930,518 bytes`, SHA-256 `22432F4AB2E30AA63DB7C4A4B7E3E12FEAD6BED9FCCBD9AE2AD3DD11A67993C`, `zipfile.testzip() = None`.
- The final jar was backed up/replaced atomically on `172.21.255.103` at the requested `server1/mods` filename and verified by the same SHA-256.
- `routeTextureGenerationThreads` is set to `2` in the backed-up-and-edited server config. No restart was performed; runtime acceptance remains pending controlled restart and observation.

### Mixin package ownership recovery supplement (2026-09-24)

The remote restart exposed a Mixin class-loading error: `RailTick1Logic` had been placed under the package owned by `mtr.mixins.json` (`org.mtr.mixin`). Mixin forbids directly referencing helper classes from that package. The helper and its test are now under `org.mtr.mod.route`, while only `RailTick1Mixin` remains in the mixin package. The targeted regression test and full Fabric build passed.

Final jar: `fabric/build/libs/fabric-4.0.5.jar`, 86,930,537 bytes, SHA-256 `430966656F8AF9C1D5C8FA6C64B7000150D0AC1F097290963A2ED36FD665F222`; `zipfile.testzip()` is `None`. The corrected jar was backed up and atomically installed on `172.21.255.103`; `routeTextureGenerationThreads` remains `2`. The server Java process was not restarted by the agent, so runtime load and performance acceptance remain pending a controlled restart.