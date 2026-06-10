# ai-agent-scaffold-lite

一个基于 Spring Boot 3.4.3 的轻量级 AI Agent 脚手架，集成了 Google ADK、Spring AI、LangChain4j，以及工作区文件操作和文档生成能力。

## 项目结构

- `ai-agent-scaffold-lite-api`：对外接口层，定义服务接口、DTO 和统一响应体
- `ai-agent-scaffold-lite-app`：应用启动层，负责 Spring Boot 启动、自动装配和 Agent 配置加载
- `ai-agent-scaffold-lite-domain`：领域层，承载核心业务逻辑
- `ai-agent-scaffold-lite-infrastructure`：基础设施层，负责外部依赖、工具和实现细节
- `ai-agent-scaffold-lite-trigger`：触发层，提供 HTTP 接口入口
- `ai-agent-scaffold-lite-types`：通用类型、枚举和异常定义

## 核心能力

- Agent 会话创建
- Agent 对话与流式对话
- 获取可用智能体配置
- 工作区文件查询、读取、搜索、写入、替换
- 生成 PDF / Word 文档
- 自动装配 Agent 配置

## 运行环境

- Java 17
- Maven 3.9+
- MySQL 8.x
- 可用的 AI 模型服务与相关配置

## 启动方式

默认启动配置在 `ai-agent-scaffold-lite-app/src/main/resources/application.yml`，端口为 `8091`。

开发环境会加载：

- `classpath:agent/only-one-agent.yml`

你也可以切换到其他 Agent 配置文件，例如：

- `classpath:agent/test-agent.yml`
- `classpath:agent/parallel_research_app.yml`
- `classpath:agent/rag-agent.yml`

### 本地启动

```bash
mvn clean package -DskipTests
java -jar ai-agent-scaffold-lite-app/target/ai-agent-scaffold-lite-app.jar
```

或直接在 IDE 中运行：

```text
cn.bugstack.ai.Application
```

## 主要接口

### Agent 服务

基路径：`/api/v1/`

- `GET /api/v1/query_ai_agent_config_list`
- `POST /api/v1/create_session`
- `GET /api/v1/create_session?agentId=xxx&userId=xxx`
- `POST /api/v1/chat`
- `POST /api/v1/chat_stream`

### Workspace 服务

基路径：`/api/v1/workspace/`

- `POST /api/v1/files`
- `POST /api/v1/read`
- `POST /api/v1/search`
- `POST /api/v1/write`
- `POST /api/v1/replace`
- `POST /api/v1/document/pdf`
- `POST /api/v1/document/docx`
- `GET /api/v1/workspace/download?path=...`

## 配置说明

`ai-agent-scaffold-lite-app/src/main/resources/application-dev.yml` 中包含典型本地开发配置：

- 服务端口：`8091`
- 数据库连接：`jdbc:mysql://127.0.0.1:3306/xfg_frame_archetype`
- 线程池参数
- `ai.agent.config.enabled=true`

## 目录说明

- `docs/`：开发、部署和知识文档
- `data/`：运行时输出数据
- `target/`：Maven 构建输出

## 参考资料

- `docs/dev-ops/`
- `docs/knowledge/`
- `docs/prompt/`

