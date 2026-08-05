# Lapis-AIFuckCN2B2T — AI 驱动的聊天内容审核

用于 Paper 或 Folia 服务端的新玩家聊天自动审核。新玩家发送的聊天消息不会立即广播，而是经过聚合延迟后提交给 AI 判断是否存在其他服务器宣传、联系方式等违规内容，再决定放行或静默拦截。

插件参考了 [FuckCn2b2t](https://github.com/WindsorMacmillan/FuckCn2b2t) 的新玩家检测、违规积分和禁言旁路拦截机制，在此基础上将规则检测替换为 OpenAI 兼容的 AI 审核，并增加了聚合队列、全局 RPM 限流、Folia 兼容和阿瓦隆（假回显）模式。

## 功能

- **AI 内容审核** — 新玩家消息先进入队列，聚合后发送给 AI 判断，无本地硬编码规则
- **阿瓦隆模式** — 违规消息被拦截，仅发言者看到"发送成功"的假回显，其他玩家完全不可见
- **消息聚合** — 5 秒内消息合并为一次 AI 请求，同时送入最近 5 分钟上下文辅助判断
- **洪泛隔离** — 5 秒内达 10 条或 100 字时自动进入 5 分钟阿瓦隆隔离，不请求 AI
- **全局 RPM 限流** — AI 请求通过令牌桶调度，避免 API 超额（默认 60 RPM，4 并发）
- **累计违规禁言** — 每次违规增加积分，达到阈值自动禁言，禁言时长随次数递增
- **禁言旁路拦截** — 禁言期间私聊、告示牌、铁砧改名、书与笔均被拦截并抄送管理员
- **OP 通知** — 违规内容和旁路拦截均通知在线管理员（`aifuckcn2b2t.notify` 权限）
- **审计日志** — 所有事件记录为 JSON 格式，按日期滚动

## 工作要求

- Paper 26.2+ / Folia（或兼容的 Fork）
- Java 25
- 任意 OpenAI 兼容的 Chat Completions API（OpenAI、DeepSeek、硅基流动、One API 等均可）

## 快速开始

1. 将编译好的 `Lapis-AIFuckCN2B2T-version-all.jar` 放入 `plugins/` 目录
2. 启动服务器，生成 `plugins/Lapis-AIFuckCN2B2T/config.yml`
3. 修改配置文件中的 AI 接入信息：

```yaml
ai:
  endpoint: "https://你的API地址/v1/chat/completions"
  api-key: "你的API密钥"
  model: "你的模型名"
```

4. 执行 `/aiac reload` 重载配置

## 命令与权限

| 命令 | 权限 | 说明 |
|------|------|------|
| `/aiac reload` | `aifuckcn2b2t.admin.reload` | 重载配置（命令名可在 `config.yml` 中自定义） |
| — | `aifuckcn2b2t.bypass` | 绕过审核和禁言 |
| — | `aifuckcn2b2t.notify` | 接收违规通知 |

## 构建

```bash
# 使用项目提供的 Gradle Wrapper
./gradlew build
# 产物在 build/libs/Lapis-AIFuckCN2B2T-version-all.jar
```