<div align="center">

# llm-router

**把多个大模型接口接成一套路由、容错与成本管理内核**

Java 17 · Maven · Jackson · 无 Spring 框架依赖 · MIT

**4 种路由策略 · 6 个离线演示场景 · 63 项测试通过**

[快速体验](#快速体验) · [运行机制](#运行机制) · [接入示例](#接入示例) · [验证记录](docs/verification.md) · [设计说明](docs/design.md)

</div>

> **项目定位：** AI 辅助开发的 Java LLM 路由内核学习作品。它可嵌入现有 Java 服务，不是独立运行的 HTTP 网关或生产级模型服务。演示使用本地确定性 `FakeProvider`，无需模型 API Key。

## 它解决什么问题

一个应用接入多个模型时，接口成功并不代表任务能可靠完成：上游偶尔限流或失败、重复请求浪费调用费用、多个业务租户共享服务也会产生资源竞争。本项目把这些工程决策集中到 `LlmRouter` 中。

| 问题 | 设计方案 |
| --- | --- |
| 模型怎么选 | 优先级、预计费用、历史响应延迟（EWMA）、轮询，支持扩展策略 |
| 上游挂了怎么办 | 只重试可重试错误，耗尽后切换下一个候选；连续失败时熔断，恢复期仅允许一个半开探针 |
| 重复调用怎么处理 | LRU + TTL 响应缓存，key 包含租户、模型、全部消息、温度和 maxTokens |
| 多租户如何管理 | 独立令牌桶、用量账本、预算阈值检查与告警，指标可读 |
| 接口对接 | `LlmProvider` 接口，提供 OpenAI-compatible 非流式 HTTP 适配器 |

## 先看实际运行效果

2026-12-24 GitHub Actions 使用 JDK 17 运行 [DemoMain](src/main/java/io/github/kaltist/llmrouter/demo/DemoMain.java)，以下为实际输出中的关键结果。

| 场景 | 独立演示结果 |
| --- | --- |
| 按成本选择 | 三个合成候选中选中示例配置费用为 0 的 ollama；仅调用它一次 |
| 重试与故障转移 | primary 两次失败 → backup 成功 |
| 熔断 | flaky 连续两次失败后进入 OPEN；第三次请求直接跳过它 |
| 响应缓存 | 首次请求失败后重试成功；第二次相同请求命中缓存、无需新增 provider 调用 |
| 令牌桶限流 | 突发请求的前两次成功，第三次被拒绝 |
| 预算 | 第一次成功后估算费用 0.018 USD，超过示例阈值 0.00001 USD；告警，第二次拒绝 |

```text
calls: primary=2 (2 failed attempts) backup=1

call 1 -> provider=steady, flaky circuit=CLOSED, flaky calls=1
call 2 -> provider=steady, flaky circuit=OPEN, flaky calls=2
call 3 -> provider=steady, flaky circuit=OPEN, flaky calls=2

second identical call -> provider=primary model=primary-default latency=0ms cost=0.000000 USD cacheHit=true tokens=8+9
calls to provider=2 (first call retried, second served from cache)

[budget alert] tenant=team-a spent=0.018000 USD budget=0.000010 USD
second call -> rejected: budget exceeded for tenant 'team-a': spent 0.018000 USD of 0.000010 USD
```

[查看全部输出、测试分布和复现命令](docs/verification.md) · [本次 CI 日志](https://github.com/Kal-tist-star/llm-router/actions/runs/51575148158)

> 场景中的模型名、单价、返回文本均为合成演示数据；延迟为进程内实际计时，含模拟延迟。它们不代表真实模型能力、供应商价格、账单或性能基准。

## 快速体验

准备 **JDK 17** 和 **Maven**，下载或克隆本项目：

```sh
git clone https://github.com/Kal-tist-star/llm-router.git
cd llm-router
mvn test
mvn -q compile exec:java "-Dexec.mainClass=io.github.kaltist.llmrouter.demo.DemoMain"
```

首次构建需要 Maven 下载依赖，运行 DemoMain 不访问真实模型接口，也不需要 API Key。测试使用内存 provider 或本地 HTTP 桩。

## 运行机制

```mermaid
flowchart TD
    A["ChatRequest"] --> B{"已达预算阈值？"}
    B -- 是 --> X["拒绝 / 记指标"]
    B -- 否 --> C{"租户令牌充足？"}
    C -- 否 --> X
    C -- 是 --> D{"缓存命中？"}
    D -- 是 --> H["返回缓存响应 / 本次费用为 0"]
    D -- 否 --> E["健康候选 → 路由策略排序"]
    E --> F{"熔断允许尝试？"}
    F -- 否 --> N["尝试下一个候选"]
    F -- 是 --> G["调用 Provider"]
    G -- 成功 --> I["更新 EWMA / 记账 / 缓存 / 指标"]
    I --> J["ChatResponse"]
    H --> J
    G -- 失败 --> P["更新熔断状态 / 失败指标"]
    P --> K{"可重试且仍有尝试次数？"}
    K -- 是 --> L["线性退避"]
    L --> F
    K -- 否 --> N
    N -- 有候选 --> F
    N -- 无候选 --> M["RouterException"]
```

| 组件 | 职责 |
| --- | --- |
| `RoutingStrategy` | 候选排序。成本策略按估算 prompt tokens + maxTokens 乘对应单价排序；延迟策略按已观察到的响应 EWMA 排序 |
| `LlmRouter` | 请求前检查、缓存、候选遍历、按 provider 重试和故障转移 |
| `RetryPolicy` / `CircuitBreaker` | 按错误分类线性退避；CLOSED → OPEN → HALF_OPEN |
| `TokenBucketRateLimiter` | 按租户独立的令牌桶 |
| `ResponseCache` | 带租户隔离的响应 key、LRU 与 TTL |
| `UsageLedger` / `RouterMetrics` | 内存记账、预算阈值告警和计数器快照 |
| `OpenAiCompatibleProvider` | 用 JDK HttpClient + Jackson 实现 `/chat/completions` 适配 |

### 一个关键的设计边界：预算不是严格的消费上限

`UsageLedger` 在调用前检查已记账金额是否 `spent >= budget`，达到或超过阈值就拒绝；调用成功后根据返回 usage 与配置单价计算费用并记账，达到阈值触发一次告警。由于未进行费用预留和原子并发预占，**本次请求和并发在途请求仍可能造成超支**。预算前置检查发生在缓存之前；失败尝试不记入当前账本，外部服务却可能收费。

缓存命中返回 `cacheHit=true`、`costUsd=0`、`latencyMs=0`，表示本次不调用 provider，并非用户端总延迟为零。

## 接入示例

此项目未声明已发布到 Maven Central。在本地源码目录运行 `mvn install` 安装后，其他 Maven 项目可以引用：

```xml
<dependency>
    <groupId>io.github.kaltist</groupId>
    <artifactId>llm-router</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

先利用内存 provider 验证集成，不调用外部模型：

```java
import io.github.kaltist.llmrouter.core.ChatMessage;
import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.core.ChatResponse;
import io.github.kaltist.llmrouter.demo.FakeProvider;
import io.github.kaltist.llmrouter.gateway.LlmRouter;
import io.github.kaltist.llmrouter.gateway.RetryPolicy;
import io.github.kaltist.llmrouter.gateway.UsageLedger;
import io.github.kaltist.llmrouter.provider.ProviderSpec;
import io.github.kaltist.llmrouter.routing.PriorityRoutingStrategy;

public class RouterExample {
    public static void main(String[] args) {
        var primary = new FakeProvider("primary", 5, 2);
        var backup = new FakeProvider("backup", 10, 0);

        var ledger = new UsageLedger(new UsageLedger.LoggingAlertSink());
        ledger.setBudget("team-a", 5.0);

        var router = LlmRouter.builder()
                .providers(ProviderSpec.of(primary, 0.5, 1.5, 1),
                           ProviderSpec.of(backup, 0.6, 1.8, 2))
                .routingStrategy(new PriorityRoutingStrategy())
                .retryPolicy(new RetryPolicy(2, 5))
                .ledger(ledger)
                .build();

        ChatResponse response = router.chat(
                ChatRequest.of("team-a", ChatMessage.user("hello")));
        System.out.println(response.provider()); // backup
        System.out.println(router.metrics().snapshot());
    }
}
```

接入真实的兼容模型接口时，替换为 `OpenAiCompatibleProvider(name, baseUrl, apiKey, defaultModel)`，配置自己的 endpoint（baseUrl 末尾由适配器拼接 `/chat/completions`）、模型和单价。密钥从外部配置或环境变量读取，不要提交仓库。真实供应商接入本次未验证。

## 验证与设计取舍

**63 项 Maven/JUnit 测试全部通过，0 失败、0 错误、0 跳过。** 本次使用 JDK 17，在只增加验证 workflow 的独立分支运行，Java 源码及测试与 main 基线一致。6 个离线场景也正常完成。

| 测试范围 | 数量 |
| --- | ---: |
| 请求构造与 token 估算 | 9 |
| 路由、容错、缓存、限流、账本及全链路 | 39 |
| 四种路由策略 | 9 |
| OpenAI 兼容适配器（本地 HTTP 桩） | 6 |
| **总计** | **63** |

- **按错误重试：** 429、5xx、I/O 和超时为可重试错误；400 等其他 4xx 不重试同一 provider，可转向后续候选。
- **Token 估计：** 缺少 usage 时使用按字符近似的估计器，不是实际模型 tokenizer。
- **灵活扩展：** 实现 `RoutingStrategy`、`LlmProvider`、`RouterClock` / `Sleeper` 或 `UsageLedger.AlertSink` 即可切换策略、提供方、时钟或告警。
- **明确限制：** 未实现流式 SSE、工具编排、租户认证、集中式分布式状态和真实账单对账；缓存含请求内容，生产集成需要独立数据安全与隐私评估。本次无真实模型调用、生产并发压测或性能承诺。

更完整的 [设计说明](docs/design.md) 和 [可复现测试记录](docs/verification.md)。

## 项目结构

```text
src/main/java/io/github/kaltist/llmrouter/
├── core/       请求、响应、token 估算与异常
├── provider/   Provider 接口及 HTTP 适配
├── routing/    4 种路由策略与延迟追踪
├── gateway/    路由内核、熔断、缓存、限流、用量与指标
└── demo/       无密钥、无真实模型网络的演示
src/test/       JUnit 逻辑与 HTTP 桩测试
docs/           架构、设计取舍与实际验证
```

[MIT License](LICENSE)
