# 运行验证与完整演示输出

## 本次验证

- 日期：2026-12-24
- JDK：Temurin 17.0.21+2
- 源码基线：[`8b8e509`](https://github.com/Kal-tist-star/llm-router/commit/8b8e5090df62fc8b53df9b7871c55b6e8fbdc356)
- 独立验证分支仅新增测试工作流，未修改 Java 源码、测试、POM；[本次 CI 记录](https://github.com/Kal-tist-star/llm-router/actions/runs/51575148158)
- Maven/JUnit：**63 个测试通过，0 失败、0 错误、0 跳过**
- 演示：6 个场景和指标快照正常输出，无真实模型调用，不需要模型 API Key

| 测试类 | 通过数 | 验证内容 |
| --- | ---: | --- |
| ChatRequestTest | 6 | 请求校验与默认值 |
| TokenEstimatorTest | 3 | 近似 token 估计 |
| CircuitBreakerTest | 7 | 三态熔断、单探针与 provider 隔离 |
| LlmRouterTest | 19 | 路由、重试降级、缓存、限流、预算、指标链路 |
| ResponseCacheTest | 5 | LRU、TTL、隔离与缓存命中 |
| TokenBucketRateLimiterTest | 4 | 突发容量、补充速率与租户隔离 |
| UsageLedgerTest | 4 | 用量记账、阈值、一次告警与重设预算 |
| OpenAiCompatibleProviderTest | 6 | 本地 HTTP 桩、请求形状、错误分类和 usage 回退 |
| RoutingStrategiesTest | 9 | 四种路由策略及边界 |
| **总计** | **63** | **全部通过** |

## 本机复现

从 [项目主页](../README.md) 下载源码，准备 JDK 17 和 Maven；首次构建需要 Maven 下载依赖。演示本身不访问外部模型网络，测试中的 HTTP 适配器连接本地桩服务。

```sh
mvn test
mvn -q compile exec:java "-Dexec.mainClass=io.github.kaltist.llmrouter.demo.DemoMain"
```

## 实际运行输出

以下为上述 CI 运行的程序标准输出（仅移除 GitHub Actions 时间戳和运行器环境日志）。`FakeProvider` 通过固定延迟、失败次数和回显生成合成响应；费用由示例配置单价估算，不是服务商实际售价、账单或性能基准。测量的延迟随运行环境变化。

```text
llm-router demo: routing, failover, caching, rate limiting and budgets (no network needed)

=== 1. Cost-based routing ===
cost strategy picks -> provider=ollama model=ollama-default latency=43ms cost=0.000000 USD cacheHit=false tokens=22+13
prices per 1K tokens (prompt/completion): openai 2.50/10.00, deepseek 0.27/1.10, ollama free
calls: openai=0 deepseek=0 ollama=1

=== 2. Retry and failover ===
first call -> provider=backup model=backup-default latency=10ms cost=0.016800 USD cacheHit=false tokens=7+7
calls: primary=2 (2 failed attempts) backup=1

=== 3. Circuit breaker opens after repeated failures ===
call 1 -> provider=steady, flaky circuit=CLOSED, flaky calls=1
call 2 -> provider=steady, flaky circuit=OPEN, flaky calls=2
call 3 -> provider=steady, flaky circuit=OPEN, flaky calls=2

=== 4. Transient retry + response cache ===
first call (retried once) -> provider=primary model=primary-default latency=3ms cost=0.017500 USD cacheHit=false tokens=8+9
second identical call -> provider=primary model=primary-default latency=0ms cost=0.000000 USD cacheHit=true tokens=8+9
calls to provider=2 (first call retried, second served from cache)

=== 5. Per-tenant rate limit ===
request 1 -> served by primary
request 2 -> served by primary
request 3 -> rejected: rate limit exceeded for tenant 'default'

=== 6. Per-tenant budget ===
[budget alert] tenant=team-a spent=0.018000 USD budget=0.000010 USD
first call -> provider=paid model=paid-default latency=0ms cost=0.018000 USD cacheHit=false tokens=6+6
budget spent=0.018000 USD
second call -> rejected: budget exceeded for tenant 'team-a': spent 0.018000 USD of 0.000010 USD

=== Metrics snapshot ===
Snapshot[requests=2, successes=1, failures=0, cacheHits=0, rateLimited=0, budgetRejected=1, retries=0, providerAttempts={paid=1}, providerFailures={}, providerSuccesses={paid=1}]
```

最后一段刻意演示预算阈值的边界：第一次请求时余额尚未触及阈值，因此完成调用后实际计算费用超过预算，触发一次告警；后续请求在前置检查时拒绝。账本不预留本次调用的费用，因此不是严格的最大消费额担保。

## 当前验证边界

本次验证不涉及真实 API、真实模型质量对比、生产压测、跨进程共享状态或外部账单。测试与演示基线相同，后续展示更新仅涉及文档。