# Jev 过载分诊 + 硬核止血 — 双轨方案

> 状态：生产路径未采用。当前生产设计使用确定性的 tick 延迟门控、coordinator-busy 推迟和本地回退；Jev 仅保留为离线运维分析工具，避免服务端进程引入外部 API、密钥和网络阻塞。

> 目标：**并行更快、墙钟更短**，不在乎瞬时 core 占用。
> 约束：E5-2670 v2 单核弱（2.5GHz）、Fabric 1.20.1 专用构建、单主线程模拟不可并行。

## 1) 用 Jev 做什么（System One 定位）

**不是**让 Jev 去算 CPU 百分比——那是代码能精确算的。Jev 只做一件事：
> 把“**这次过载是谁引起的、该走哪条分支**”这类需要语义理解的判断，变成**可代码消费的 typed 判断**。

这正好符合 TypeSafe 的 guidance：*Code owns the workflow; the model supplies programmable common sense*。

### State

一次分诊的 state 是**结构化观测快照**，不是一句话：

```json
{
  "overload_report": "2026-09-17 Multicraft 报 overloading / TPS 掉到 16",
  "metrics": {
    "proc_cores": 1.27,
    "route_cores": 0.36,
    "sim_cores": 0.82,
    "generation": { "state": "cold_start", "duration_ms": 369000, "validated_objects": 118896, "in_libz_pct": 63 }
  },
  "coordinator_stack": "generate -> RouteAssetCas.find -> validateObject -> RouteAssetHash.sha256 + ImageIO.read",
  "recent_log": "event=start generation_threads=8; event=periodic_refresh_deferred",
  "world_state": { "view_distance": 18, "simulation_distance": 18, "retained_revisions": 3 }
}
```

### Questions（一次并行发三个，取 code 消费）

| id | primitive | 含义 | 选项/阈值如何被代码消费 |
|---|---|---|---|
| `root_cause` | **Choice** | 本次过载的主因是谁？ | `{cold_start_cas_validation, periodic_enumeration, simulation_rail_tick, gc_or_io, player_load}` → 路由到不同 handler |
| `should_defer` | **Noul** | 是否应推迟/降级当前 generation？ | `noul > 0.7` 且 `confidence > 0.6` 时走 defer 分支，否则继续 |
| `integrity_risk` | **Score** | “跳过完整 PNG 解压校验、只做存在性检查”的风险等级 | `["可接受(404优雅回退)", "需审计", "不可接受"]` → 决定走持久化索引(A)还是轻量复用(B) |

> 关键点：**confidence 是第二轴**。`should_defer.noul=0.55` 即使偏 yes，只要 confidence 低就不该自动降级——这是 `confidence-gated routing` 模式。

## 2) 硬核止血（不依赖 Jev 也必须做）

profiler 已定案：**63% 在 libz**，`find() -> validateObject()` 每次读 PNG、SHA-256、ImageIO 重编码。`verifiedObjects` 是内存 ConcurrentHashMap，重启即清空 → 每次重启重验 12 万对象 ≈ **6.1 分钟 @ ~1 核**。

**修复 A（推荐，已实现为可选补丁）：持久化 VerifiedStamp 索引**

- 写入 `v{n}/repository/verified-index.json`（size, mtime, fileKey 的最小持久化形式）
- 启动时加载，`find()` 命中则直接返回，未命中再走完整校验
- 语义与现有进程内信任模型**完全一致**（原来也只比 size/mtime/fileKey）
- 效果：冷启动 6 分钟 → 0，每 60s 的脉冲仍保留完整校验（servlet 对外仍校验）

**修复 B（备选，不推荐默认）：复用路径轻量化**

- `generate()` 的复用判断改用 `isRegularFile + size边界`，servlet 对外仍完整校验
- 代价：损坏但存在的文件会留在 manifest，客户端取到时 404 并回退本地渲染（优雅失败但需接受）

## 3) Jev 在线调用（真实 API）

`POST https://api.typesafe.ai/v1/systemone` 需 `TYPESAFE_API_KEY`（在 https://console.typesafe.ai 创建）。

已提供 `server-ops/jev-triage.py`（Python SDK）与 `RouteAssetOverloadGovernor.java`（Java 侧封装，带无 key 回退）。

本地无 key 时，governor 按**确定性规则**回退（不伪造 Jev 置信度），保证服务器不依赖外网即可止血。

## 4) 建议的落地顺序

1. **先合 A** → 重启即生效，风险最低
2. 再按需启用 Jev governor → 把“是否 defer generation”的决策从固定 60s 改为** MSPT 感知 + Jev 分诊**
3. B 仅在你明确接受“损坏文件优雅 404”语义后启用
