# llm-router

一个零依赖的 Java LLM 路由网关内核：**多模型路由、重试与故障转移、熔断、响应缓存、令牌桶限流、租户预算控制和用量账本**。

不绑定任何 HTTP 框架，不依赖 Spring，不要求 API Key 才能跑起来——测试和演示全部基于内存中的假 provider，`mvn test` 即可验证所有行为。

> 定位：给「接了好几个大模型、要控制成本与稳定性」的 Java 服务提供一个可直接嵌入的路由内核，而不是又一个 OpenAI SDK 包装。

## 特性

| 模块 | 能力 |
|---|---|
| 路由策略 | 优先级 / 成本估算 / 延迟感知(EWMA) / 轮询，可插拔 `RoutingStrategy` |
| 稳定性 | 按错分类重试（仅可重试错误）、线性退避、provider 级故障转移、三态熔断器（closed/open/half-open） |
| 成本控制 | 按 token 单价估算成本、LRU+TTL 响应缓存（命中不计费）、租户级预算与超支告警 |
| 流量治理 | 每租户令牌桶限流、请求/成功/失败/延迟/各 provider 尝试次数指标快照 |
| Provider 适配 | `LlmProvider` 接口 + 开箱的 OpenAI 兼容 HTTP 实现（`/chat/completions`） |
| 零框架依赖 | 只依赖 Jackson，纯 JDK 17 |

## 架构

```
ChatRequest ──▶ LlmRouter
                   ├─ 预算预检查 (UsageLedger)
                   ├─ 限流 (TokenBucketRateLimiter, 按 tenant)
                   ├─ 响应缓存 (ResponseCache)
                   ├─ 候选排序 (RoutingStrategy: priority/cost/latency/round-robin)
                   ├─ 按 provider 尝试:
                   │     熔断检查 → 重试(可重试错误+退避) → 故障转移到下一个
                   ├─ 熔断器 / 延迟追踪 / 延迟EWMA 更新
                   └─ 账本记账 + 指标统计 + 缓存写回
```

## 快速开始

```xml
<dependency>
  <groupId>io.github.kaltist</groupId>
  <artifactId>llm-router</artifactId>
  <version>0.1.0-SNAPSHOT</version>
</dependency>
```

```java
LlmProvider openai = new OpenAiCompatibleProvider("openai", "https://api.openai.com/v1", "sk-...", "gpt-4o-mini");
LlmProvider deepseek = new OpenAiCompatibleProvider("deepseek", "https://api.deepseek.com", "sk-...", "deepseek-chat");

UsageLedger ledger = new UsageLedger(new UsageLedger.LoggingAlertSink());
ledger.setBudget("team-a", 5.0);

LlmRouter router = LlmRouter.builder()
        .providers(
                ProviderSpec.of(openai, 0.15, 0.60, 1),     // 每 1K token 的输入/输出价，数字越小越便宜
                ProviderSpec.of(deepseek, 0.27, 1.10, 2))
        .routingStrategy(new CostRoutingStrategy())
        .retryPolicy(new RetryPolicy(2, 100))             // 最多 2 次尝试，退避 100ms
        .circuitBreaker(new CircuitBreaker(3, 30_000, RouterClock.system()))
        .rateLimiter(new TokenBucketRateLimiter(60, 10, RouterClock.system()))
        .ledger(ledger)
        .build();

ChatResponse response = router.chat(new ChatRequest(null,
        List.of(ChatMessage.system("You are a concise assistant."),
                ChatMessage.user("用一句话解释 CAP 定理")),
        0.3, 256, "team-a"));

System.out.println(response.content());
System.out.println(response.provider() + " / " + response.costUsd() + " USD");
```

也可以直接用 `ChatRequest.of("team-a", ChatMessage.user("你好"))` 或 `ChatRequest.simple("你好")` 构造请求。

## 运行演示

不需要网络和 API Key：

```powershell
mvn -q compile exec:java "-Dexec.mainClass=io.github.kaltist.llmrouter.demo.DemoMain"
```

演示覆盖 6 个场景，下面是本机的一次真实输出（时间为模拟的 provider 延迟，其余数字来自实际计算）：

```text
=== 1. Cost-based routing ===
cost strategy picks -> provider=ollama model=ollama-default latency=42ms cost=0.000000 USD cacheHit=false tokens=22+13
calls: openai=0 deepseek=0 ollama=1

=== 2. Retry and failover ===
first call -> provider=backup ... tokens=7+7
calls: primary=2 (2 failed attempts) backup=1

=== 3. Circuit breaker opens after repeated failures ===
call 1 -> provider=steady, flaky circuit=CLOSED, flaky calls=1
call 2 -> provider=steady, flaky circuit=OPEN, flaky calls=2
call 3 -> provider=steady, flaky circuit=OPEN, flaky calls=2

=== 4. Transient retry + response cache ===
first call (retried once) -> provider=primary ... cacheHit=false
second identical call -> provider=primary ... cacheHit=true
calls to provider=2 (first call retried, second served from cache)

=== 5. Per-tenant rate limit ===
request 1 -> served by primary
request 2 -> served by primary
request 3 -> rejected: rate limit exceeded for tenant 'default'

=== 6. Per-tenant budget ===
[budget alert] tenant=team-a spent=0.018000 USD budget=0.000010 USD
second call -> rejected: budget exceeded for tenant 'team-a': spent 0.018000 USD of 0.000010 USD
```

（完整输出见 `mvn ... DemoMain` 运行结果。）

## 测试

```powershell
mvn test
```

63 个测试，覆盖：

- `core`：请求构造与校验、token 估算
- `gateway`：熔断器状态机、令牌桶、LRU+TTL 缓存、账本与告警、路由器全链路（优先级/成本路由、故障转移、重试与退避、非可重试错误直通、熔断跳过、缓存命中、限流、预算拒绝、延迟更新）
- `routing`：四个策略的排序规则与边界（空列表、并列、成本随请求 `maxTokens` 变化）
- `provider`：OpenAI 兼容实现对着本地 `HttpServer` 桩验证请求形状、鉴权头、模型覆盖、429/400/空 choices/连接拒绝/缺失 usage 估算

## 设计取舍

- **重试只针对可重试错误**：`ProviderException.retryable()` 由 provider 适配器给出判断（HTTP 429/5xx/超时 → true，400 → false），路由器不靠猜。
- **熔断器半开只放一个探针**：`HALF_OPEN` 状态下只有一个请求能拿到令牌，避免恢复瞬间被流量打垮。
- **缓存 key 含租户、模型、全部消息、温度、maxTokens**：不同请求参数不会串；命中返回 `costUsd=0, cacheHit=true`。
- **预算在请求前检查、请求后记账**：硬上限不超发，但一次超支由 `isOverBudget` + 告警暴露给调用方，不静默吞掉。
- **没有任何 Spring/Netty 依赖**：保持内核可在任意 HTTP 栈、任意框架里嵌入。

更细的模块与扩展点说明见 [docs/design.md](docs/design.md)。

## 扩展点

- 新路由策略：实现 `RoutingStrategy`
- 新 provider：实现 `LlmProvider`（参考 `OpenAiCompatibleProvider`）
- 自定义时钟/睡眠：实现 `RouterClock` / `Sleeper`，便于测试
- 账本告警：实现 `UsageLedger.AlertSink`

## License

MIT