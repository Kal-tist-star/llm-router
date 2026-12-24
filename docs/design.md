# llm-router 设计说明

## 1. 目标

在「一个 Java 服务要调用多个大模型」的场景下，提供一层**路由内核**，解决四类问题：

1. **选谁**：优先级 / 成本 / 延迟 / 轮询，可插拔。
2. **挂了怎么办**：可重试错误重试、provider 级故障转移、熔断器隔离持续失败的 provider。
3. **花多少钱**：按单价估算、缓存命中免单、租户预算阈值预检查 + 调用后记账与告警。
4. **扛不扛得住**：租户级令牌桶限流，指标可读。

不依赖 Spring 或 HTTP 服务框架；HTTP 适配使用 JDK 17 的 HttpClient 和 Jackson。Jackson Databind 是运行时依赖，JUnit 仅用于测试。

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
4. 缓存查询 → 命中直接返回（`cacheHit=true`，本次账本费用与延迟字段为 0，不再调用 provider）；因此已经触及预算或被限流的请求，不能靠缓存绕过前置检查
5. 取健康 provider 列表（`healthy()==true`），为空抛 `RouterException`
6. 策略排序（`RoutingStrategy.order`）
7. 逐个 provider：
   - 内层尝试 `attempt = 1..maxAttempts`：每次先检查熔断器 `allow(name)`，若为 false 则跳过该 provider；否则调用 `provider.chat` 并计时
   - 成功 → 更新延迟 EWMA、按 usage 和配置单价记账、写缓存、记指标、返回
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

- `UsageLedger.setBudget(tenant, usd)`；`isOverBudget(tenant)` 比较已记账金额是否 `spent >= budget`。无配置预算的租户不因此拒绝请求。
- 请求前检查：已达或超过阈值直接拒绝。不预测并预留本次费用，也没有把预算检查、调用、记账做成原子事务；已获准的请求（含并发在途请求）可能造成超支，所以不是严格的消费上限。
- 请求成功后记账：`record(tenant, usage, costUsd)`；达到或超过阈值时 `AlertSink` 一次告警，重设预算后重新启用告警。默认构造的 sink 不执行额外操作；演示显式启用了 `LoggingAlertSink`。
- 费用由 provider 返回的 usage（缺失时按字符近似估计）和配置的每千 token 单价计算，并非真实外部账单。失败尝试不计入该账本，外部服务仍可能产生费用。

### 3.6 指标

`RouterMetrics` 维护请求、成功、失败、缓存命中、限流/预算拒绝、重试以及每 provider 的尝试、成功和失败次数；`snapshot()` 提供 `Snapshot` 记录，供调用方接入日志或监控。延迟由 `LatencyTracker` 单独维护成功响应的每 provider EWMA，本项目未实现 Prometheus 导出器。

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
- 不做跨进程共享限流、缓存、预算或指标状态；这些组件均为内存实现，持久化及多实例一致性由调用方扩展。
- 不做身份认证、租户授权或密钥管理。缓存含请求消息；生产集成前应评估数据保留、脱敏和隔离要求。
- 不做真实模型质量对比或生产性能承诺；[验证与演示](verification.md) 给出本次离线测试结果。