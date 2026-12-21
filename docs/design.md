# llm-router 设计说明

## 1. 目标

在「一个 Java 服务要调用多个大模型」的场景下，提供一层**路由内核**，解决四类问题：

1. **选谁**：优先级 / 成本 / 延迟 / 轮询，可插拔。
2. **挂了怎么办**：可重试错误重试、provider 级故障转移、熔断器隔离持续失败的 provider。
3. **花多少钱**：按单价估算、缓存命中免单、租户预算硬上限 + 告警。
4. **扛不扛得住**：租户级令牌桶限流，指标可读。

不依赖 Spring，不依赖 HTTP 框架；HTTP 适配放在 provider 实现里。

## 2. 模块

```
core       ChatMessage / ChatRequest / ChatResponse / TokenUsage / TokenEstimator / 异常
provider   LlmProvider 接口、ProviderSpec(价格与优先级)、OpenAiCompatibleProvider
routing    RoutingStrategy 接口与四种实现、LatencyTracker(EWMA)
gateway    LlmRouter、RetryPolicy、CircuitBreaker、TokenBucketRateLimiter、ResponseCache、UsageLedger、RouterMetrics
demo       FakeProvider + DemoMain（离线演示）
```

### 请求流程（`LlmRouter.chat`）

1. 指标 `recordRequest`
2. 租户预算预检查 → 超支抛出 `BudgetExceededException`
3. 租户限流 → 拒绝抛出 `RateLimitExceededException`
4. 缓存查询 → 命中直接返回（`cacheHit=true`，费用 0）
5. 取健康 provider 列表（`healthy()==true`），为空抛 `RouterException`
6. 策略排序（`RoutingStrategy.order`）
7. 逐个 provider：
   - 熔断器 `allow(name)` 为 false → 跳过
   - 内层重试 `attempt = 1..maxAttempts`：调用 `provider.chat` 并计时；成功 → 更新延迟 EWMA、记账、写缓存、记指标、返回
   - 失败 → 熔断器 `onFailure`、记失败指标；仅当异常是 `ProviderException` 且 `retryable()` 才退避重试，否则跳出换下一个 provider
8. 全部失败 → `RouterException("all providers failed after X attempt(s), skipped Y provider(s); last error: ...")`

## 3. 关键设计点

### 3.1 错误分类

`ProviderException` 带 `retryable` 标志；`OpenAiCompatibleProvider` 的判定：HTTP 429 或 5xx 可重试，其余 4xx 不可重试，IO/超时可重试。

### 3.2 熔断器

- 三个状态：`CLOSED` → `OPEN`（连续失败达到阈值）→ `HALF_OPEN`（`openDurationMs` 到期）→ `CLOSED`（探针成功）或 `OPEN`（探针失败）。
- `HALF_OPEN` 只有一个探针令牌，保证恢复期只放一个请求。
- 通过构造注入 `RouterClock`，测试用 `MutableClock` 推进时间，不真等 30 秒。

### 3.3 响应缓存

- LRU 容量 + TTL（`LinkedHashMap` accessOrder）。
- key 由 tenant、model、messages、temperature、maxTokens 决定。
- 命中返回的 `ChatResponse` 为 `costUsd=0, latencyMs=0, cacheHit=true`。

### 3.4 令牌桶限流

- 按租户独立桶：容量 `capacity`，每秒补充 `refillPerSecond`。
- 令牌连续补充（按毫秒比例），测试可注入时钟精确断言。

### 3.5 预算与账本

- `UsageLedger.setBudget(tenant, usd)`；`isOverBudget(tenant)` 查 `spent > budget`。
- 请求前检查：超支直接拒绝（硬上限，不超发）。
- 请求后记账：`record(tenant, usage, costUsd)`，超支时触发 `AlertSink` 告警（默认实现打日志，不抛异常）。

### 3.6 指标

`RouterMetrics` 维护计数器与每 provider 的尝试/成功/失败次数，`snapshot()` 输出 `Snapshot` 记录，用于接 Prometheus 或日志。

## 4. 扩展方式

| 扩展点 | 接口/类 |
|---|---|
| 新路由策略 | `RoutingStrategy` |
| 新 provider | `LlmProvider` |
| 限流器 | `TokenBucketRateLimiter`（每租户独立桶） |
| 新缓存实现 | 自定义同名接口或直接替换 `ResponseCache` |
| 时间控制 | `RouterClock` / `Sleeper` |

## 5. 非目标

- 不做流式输出（SSE）与工具调用编排——那是另一个职责层。
- 不做多租户持久化存储（账本为内存实现，持久化由调用方扩展）。