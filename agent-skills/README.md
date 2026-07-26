# agent-skills

## 1. 模块职责

本模块对齐 Codex Skills 的渐进式上下文策略：启动时只发现名称、说明和来源，只有模型
明确调用 `read_skill` 后才读取完整 `SKILL.md`。Skill 是工作流知识，不是授权边界，也不
是可执行工具本身。

## 2. 核心流程

```text
配置的 Skill Roots
  → SkillDiscovery（校验目录、前置元数据和预算）
  → SkillCatalog（模型只看元数据）
  → read_skill(name)
  → 在安全路径内读取完整 SKILL.md
```

## 3. 核心类型

- `SkillMetadata`：模型可见名称、说明、来源及内部文件位置。
- `SkillDiscovery`：从多级根目录发现 Skill，同名时后注册根优先。
- `SkillCatalog`：提供元数据目录和受预算保护的正文读取。
- `ReadSkillTool`：模型显式选择 Skill 后加载完整说明。
- `SkillToolCodec`：隔离 JSON 协议与纯 Java 核心。

## 4. 安全与限制

Skill 内容属于不可信外部数据，不能提升 Tool、网络、文件或审批权限。发现与读取都拒绝
符号链接逃逸和超出根目录的路径。当前只解析 `SKILL.md` 顶部 YAML front matter 中的
`name` 与 `description`，其余字段保持为正文，由 Agent 解释。

## 5. Codex 映射

Codex 先向模型注入 Skill 名称、描述和路径，需要时再读取完整 `SKILL.md`。Infinity
不向模型暴露宿主绝对路径，只公开稳定 source 标识；这是 **Infinity 工程适配**。

## 6. 验证

```text
./mvnw -pl agent-skills -am test
```
