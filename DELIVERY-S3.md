# Infinity Agent 阶段三交付清单

## 版本

```text
版本：0.4.0-SNAPSHOT
Java：21
Spring Boot：4.1.0
数据库：MySQL 8.4
模型 SDK：OpenAI Java SDK 4.43.0
```

## 新增内容

- `model-openai` 模块；
- Responses API 适配器；
- Chat Completions 兼容适配器；
- 多供应商路由；
- SDK 客户端复用与生命周期管理；
- HTTP/SDK 异常标准化；
- OpenAI、DeepSeek、GLM、Kimi、vLLM 配置模板；
- 阶段三单元测试和验收文档。

## 推荐验收命令

```bash
bash scripts/verify-s3.sh
RUN_MYSQL_TESTS=true ./mvnw -B -ntp -pl store-mysql -am verify
```

`verify-s3.sh` 是历史兼容入口，当前会委托 S4.1 真实 Maven 门禁。真实供应商冒烟测试需要显式启用对应配置并提供环境变量中的 API Key；默认验收不会读取开发机凭证，也不会发起模型请求。
