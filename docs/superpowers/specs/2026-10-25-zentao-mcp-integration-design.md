# 禅道 MCP 服务接入与多编程智能体集成设计

## 1. 背景与目标

为了让主流编程智能体（OpenCode、Codex、Pi、Ampcode、Antigravity / Cursor）能够与公司自建禅道系统互联，实现缺陷与任务的查询、详情阅读与状态流转，需要为环境配置标准的 Model Context Protocol (MCP) 服务。

- **禅道部署地址**：`http://106.14.116.120:8080/`
- **系统版本**：ZenTao 开源版 21.2
- **认证账号**：`zhangwenyun`
- **目标功能范围**：聚焦 Bug 与缺陷管理（查询、详情分析、解决与重新激活），支持多智能体无缝调用。

---

## 2. 禅道接口验证结果

经前置实测验证，系统基于官方 RESTful API v1 架构：

1. **Token 获取**：
   - 接口：`POST /api.php/v1/tokens`
   - 入参：`{"account":"zhangwenyun", "password":"..."}`
   - 响应成功并可签发 32 位 Session Token。
2. **用户与权限**：
   - 账号角色为研发（`dev`），拥有多产品访问权限（包括产品 ID 3：供应链中台）。
3. **数据读取**：
   - 当前产品下分配给该账号的名下未解决 Bug 共 24 条，包含复现步骤、优先级及截图附件引用。

---

## 3. 技术选型与运行架构

- **MCP 服务包**：采用成熟的 `@wudidada/zentao-mcp-server`（基于 `@modelcontextprotocol/sdk`，专为禅道 API v1 打造）。
- **运行模式**：采用 **stdio** 本地子进程启动方式。
  - 命令：`npx -y @wudidada/zentao-mcp-server`
  - 优点：按需唤起、零后台守护常驻消耗、日志直接定向、多智能体互不干扰。
- **底层通信**：配置 `ZENTAO_HTTP_BACKEND=curl`，规避 Node 原生长连接在部分网络环境下挂起的问题。

---

## 4. 核心环境配置

所有智能体启动 stdio 客户端时统一注入以下环境变量：

```ini
ZENTAO_BASE_URL=http://106.14.116.120:8080/api.php/v1
ZENTAO_ACCOUNT=zhangwenyun
ZENTAO_PASSWORD=Aa123456
ZENTAO_HTTP_BACKEND=curl
LOG_LEVEL=warn
```

---

## 5. 5 大智能体集成方案

### 5.1 OpenCode
- **配置文件**：`/Users/mac/.config/opencode/opencode.json`
- **配置节点**：`mcp.servers.zentao`
- **结构定义**：
  ```json
  {
    "type": "local",
    "command": ["npx", "-y", "@wudidada/zentao-mcp-server"],
    "environment": {
      "ZENTAO_BASE_URL": "http://106.14.116.120:8080/api.php/v1",
      "ZENTAO_ACCOUNT": "zhangwenyun",
      "ZENTAO_PASSWORD": "Aa123456",
      "ZENTAO_HTTP_BACKEND": "curl",
      "LOG_LEVEL": "warn"
    }
  }
  ```

### 5.2 Codex
- **配置文件**：`/Users/mac/.codex/config.toml`
- **配置节点**：`[mcp_servers.zentao]`
- **结构定义**：
  ```toml
  [mcp_servers.zentao]
  command = "npx"
  args = ["-y", "@wudidada/zentao-mcp-server"]
  startup_timeout_sec = 60

  [mcp_servers.zentao.env]
  ZENTAO_BASE_URL = "http://106.14.116.120:8080/api.php/v1"
  ZENTAO_ACCOUNT = "zhangwenyun"
  ZENTAO_PASSWORD = "Aa123456"
  ZENTAO_HTTP_BACKEND = "curl"
  LOG_LEVEL = "warn"
  ```

### 5.3 Pi
- **全局配置文件**：`/Users/mac/.pi/agent/mcp.json`
- **接入方式**：通过 CLI 命令 `pi mcp add zentao ...` 或直接更新 `mcp.json`：
  ```json
  {
    "mcpServers": {
      "zentao": {
        "command": "npx",
        "args": ["-y", "@wudidada/zentao-mcp-server"],
        "env": {
          "ZENTAO_BASE_URL": "http://106.14.116.120:8080/api.php/v1",
          "ZENTAO_ACCOUNT": "zhangwenyun",
          "ZENTAO_PASSWORD": "Aa123456",
          "ZENTAO_HTTP_BACKEND": "curl",
          "LOG_LEVEL": "warn"
        }
      }
    }
  }
  ```

### 5.4 Ampcode (Amp CLI & Desktop)
- **配置文件**：`/Users/mac/.config/amp/settings.json`
- **接入方式**：
  执行 `amp mcp add zentao --env ZENTAO_BASE_URL=... --env ZENTAO_ACCOUNT=... --env ZENTAO_PASSWORD=... --env ZENTAO_HTTP_BACKEND=curl --env LOG_LEVEL=warn -- npx -y @wudidada/zentao-mcp-server`
  并在 `amp.mcpTrustedServers` 中登记信任白名单，确保免弹窗自动允许。

### 5.5 Antigravity & Cursor
- **全局与项目配置文件**：
  - 用户级：`/Users/mac/.cursor/mcp.json`
  - 项目级：`/Users/mac/codespace/supply-hub/.cursor/mcp.json`
- **结构定义**：
  ```json
  {
    "mcpServers": {
      "zentao": {
        "command": "npx",
        "args": ["-y", "@wudidada/zentao-mcp-server"],
        "env": {
          "ZENTAO_BASE_URL": "http://106.14.116.120:8080/api.php/v1",
          "ZENTAO_ACCOUNT": "zhangwenyun",
          "ZENTAO_PASSWORD": "Aa123456",
          "ZENTAO_HTTP_BACKEND": "curl",
          "LOG_LEVEL": "warn"
        }
      }
    }
  }
  ```

---

## 6. MCP 工具契约

各智能体成功接入后，具备以下 6 项标准工具：

1. **`getMyBugs`**
   - 入参：`status`（`"active" | "resolved" | "closed" | "all"`，默认 `"active"`），`productId`（可选数字）
   - 作用：查询分配给当前用户的缺陷列表。
2. **`getBugDetail`**
   - 入参：`bugId`（数字，必填）
   - 作用：获取具体 Bug 的复现步骤（HTML 步骤/期望）、严重级别、附件图片引用及流转动作历史。
3. **`getProducts`**
   - 入参：无
   - 作用：获取用户有权限访问的全部产品信息。
4. **`resolveBug`**
   - 入参：`bugId`（数字，必填），`resolution`（包含 `resolution` 状态如 `fixed`、`duplicateBug`、`comment` 等）
   - 作用：解决缺陷并推进流程至待验证。
5. **`activateBug`**
   - 入参：`bugId`（数字，必填），`assignedTo`（重新指派账号），`openedBuild`，`comment`
   - 作用：重新激活未修复完全或验证失败的缺陷。
6. **`healthCheck`**
   - 入参：无
   - 作用：检验与禅道服务端当前的通信与鉴权状态。

---

## 7. 验证与验收标准

1. **各配置文件合法性检查**：JSON / TOML 语法无误，无格式污染。
2. **CLI / 模块级诊断命令验证**：
   - 运行 `pi mcp list` 验证 Pi 读取到 `zentao` 并成功拉取工具列表。
   - 运行 `amp mcp list` 验证 Amp 注册成功。
   - 模拟调用 OpenCode 与 Codex 的 MCP 解析器，确保正常解析。
3. **真实调用验证**：
   - 运行自动化验证脚本，确保调用 `getMyBugs` 返回数据与线上 24 条记录完全一致。
