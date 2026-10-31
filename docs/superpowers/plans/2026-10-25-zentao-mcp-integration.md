# 禅道 MCP 服务多智能体集成实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 为 OpenCode、Codex、Pi、Ampcode、Antigravity / Cursor 配置统一的禅道 MCP 服务（基于 `@wudidada/zentao-mcp-server`），实现缺陷查询、分析、解决与重新激活。

**Architecture:** 采用 MCP stdio 协议，由各个智能体在需要时通过 `npx` 本地唤起 `@wudidada/zentao-mcp-server` 进程，并通过系统 `curl` 与公司禅道 v21.2 RESTful API 通信。

**Tech Stack:** Node.js, `@modelcontextprotocol/sdk`, `@wudidada/zentao-mcp-server`, JSON/TOML 配置文件体系。

---

### Task 1: 配置 OpenCode 的禅道 MCP

**Files:**
- Modify: `/Users/mac/.config/opencode/opencode.json`

- [x] **Step 1: 备份原 OpenCode 配置文件**

```bash
cp /Users/mac/.config/opencode/opencode.json /Users/mac/.config/opencode/opencode.json.bak.$(date +%Y%m%d%H%M%S)
```

- [x] **Step 2: 在 `opencode.json` 中添加 `mcp` 配置项**

使用 Node 脚本在 `/Users/mac/.config/opencode/opencode.json` 中安全追加 `mcp` 块：

```bash
node -e '
const fs = require("fs");
const path = "/Users/mac/.config/opencode/opencode.json";
const cfg = JSON.parse(fs.readFileSync(path, "utf8"));
cfg.mcp = {
  servers: {
    zentao: {
      type: "local",
      command: ["npx", "-y", "@wudidada/zentao-mcp-server"],
      environment: {
        ZENTAO_BASE_URL: "http://106.14.116.120:8080/api.php/v1",
        ZENTAO_ACCOUNT: "zhangwenyun",
        ZENTAO_PASSWORD: "Aa123456",
        ZENTAO_HTTP_BACKEND: "curl",
        LOG_LEVEL: "warn"
      }
    }
  }
};
fs.writeFileSync(path, JSON.stringify(cfg, null, 2), "utf8");
console.log("OpenCode MCP configuration updated successfully.");
'
```

- [x] **Step 3: 校验 OpenCode 配置合法性**

```bash
node -e '
const cfg = JSON.parse(require("fs").readFileSync("/Users/mac/.config/opencode/opencode.json", "utf8"));
if (!cfg.mcp || !cfg.mcp.servers || !cfg.mcp.servers.zentao) {
  console.error("OpenCode mcp.servers.zentao missing!");
  process.exit(1);
}
console.log("OpenCode config syntax valid:", Object.keys(cfg.mcp.servers));
'
```
预期输出：`OpenCode config syntax valid: [ 'zentao' ]`

---

### Task 2: 配置 Codex 的禅道 MCP

**Files:**
- Modify: `/Users/mac/.codex/config.toml`

- [x] **Step 1: 备份原 Codex 配置文件**

```bash
cp /Users/mac/.codex/config.toml /Users/mac/.codex/config.toml.bak.$(date +%Y%m%d%H%M%S)
```

- [x] **Step 2: 向 `~/.codex/config.toml` 追加 `zentao` MCP 节点**

在 `/Users/mac/.codex/config.toml` 中添加如下段落：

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

- [x] **Step 3: 校验 Codex TOML 语法**

使用 Python `tomllib` 或 Node TOML 解析器校验：

```bash
python3 -c '
import tomllib
with open("/Users/mac/.codex/config.toml", "rb") as f:
    cfg = tomllib.load(f)
assert "zentao" in cfg.get("mcp_servers", {})
print("Codex config.toml valid. zentao server configured.")
'
```
预期输出：`Codex config.toml valid. zentao server configured.`

---

### Task 3: 配置 Pi 的禅道 MCP

**Files:**
- Create/Modify: `/Users/mac/.pi/agent/mcp.json`

- [x] **Step 1: 使用 `pi mcp add` 添加禅道服务**

```bash
pi mcp add zentao \
  --env ZENTAO_BASE_URL="http://106.14.116.120:8080/api.php/v1" \
  --env ZENTAO_ACCOUNT="zhangwenyun" \
  --env ZENTAO_PASSWORD="Aa123456" \
  --env ZENTAO_HTTP_BACKEND="curl" \
  --env LOG_LEVEL="warn" \
  -- npx -y @wudidada/zentao-mcp-server
```

- [x] **Step 2: 验证 Pi MCP 列表与工具拉取**

```bash
pi mcp list
```
预期输出：显示 `zentao` 服务正常，并列出 `getMyBugs`, `getBugDetail`, `resolveBug`, `activateBug` 等工具。

---

### Task 4: 配置 Ampcode 的禅道 MCP

**Files:**
- Modify: `/Users/mac/.config/amp/settings.json`

- [x] **Step 1: 备份原 Ampcode settings.json**

```bash
cp /Users/mac/.config/amp/settings.json /Users/mac/.config/amp/settings.json.bak.$(date +%Y%m%d%H%M%S)
```

- [x] **Step 2: 使用 `amp mcp add` 注册禅道服务**

```bash
amp mcp add zentao \
  --env ZENTAO_BASE_URL=http://106.14.116.120:8080/api.php/v1 \
  --env ZENTAO_ACCOUNT=zhangwenyun \
  --env ZENTAO_PASSWORD=Aa123456 \
  --env ZENTAO_HTTP_BACKEND=curl \
  --env LOG_LEVEL=warn \
  -- npx -y @wudidada/zentao-mcp-server
```

- [x] **Step 3: 验证 Ampcode MCP 服务状态**

```bash
amp mcp list
```
预期输出：列表包含 `zentao`，状态可用。

---

### Task 5: 配置 Antigravity / Cursor 的禅道 MCP

**Files:**
- Create/Modify: `/Users/mac/.cursor/mcp.json`
- Create/Modify: `/Users/mac/codespace/supply-hub/.cursor/mcp.json`

- [x] **Step 1: 写入全局配置 `~/.cursor/mcp.json`**

```bash
node -e '
const fs = require("fs");
const file = "/Users/mac/.cursor/mcp.json";
let cfg = { mcpServers: {} };
if (fs.existsSync(file)) {
  try { cfg = JSON.parse(fs.readFileSync(file, "utf8")); } catch(e){}
}
cfg.mcpServers = cfg.mcpServers || {};
cfg.mcpServers.zentao = {
  command: "npx",
  args: ["-y", "@wudidada/zentao-mcp-server"],
  env: {
    ZENTAO_BASE_URL: "http://106.14.116.120:8080/api.php/v1",
    ZENTAO_ACCOUNT: "zhangwenyun",
    ZENTAO_PASSWORD: "Aa123456",
    ZENTAO_HTTP_BACKEND: "curl",
    LOG_LEVEL: "warn"
  }
};
fs.writeFileSync(file, JSON.stringify(cfg, null, 2), "utf8");
console.log("Global Cursor/Antigravity mcp.json updated.");
'
```

- [x] **Step 2: 写入工作区级配置 `.cursor/mcp.json`**

```bash
mkdir -p /Users/mac/codespace/supply-hub/.cursor
node -e '
const fs = require("fs");
const file = "/Users/mac/codespace/supply-hub/.cursor/mcp.json";
let cfg = { mcpServers: {} };
if (fs.existsSync(file)) {
  try { cfg = JSON.parse(fs.readFileSync(file, "utf8")); } catch(e){}
}
cfg.mcpServers = cfg.mcpServers || {};
cfg.mcpServers.zentao = {
  command: "npx",
  args: ["-y", "@wudidada/zentao-mcp-server"],
  env: {
    ZENTAO_BASE_URL: "http://106.14.116.120:8080/api.php/v1",
    ZENTAO_ACCOUNT: "zhangwenyun",
    ZENTAO_PASSWORD: "Aa123456",
    ZENTAO_HTTP_BACKEND: "curl",
    LOG_LEVEL: "warn"
  }
};
fs.writeFileSync(file, JSON.stringify(cfg, null, 2), "utf8");
console.log("Workspace .cursor/mcp.json updated.");
'
```

- [x] **Step 3: 检查两个配置文件的 JSON 格式有效性**

```bash
node -e '
JSON.parse(require("fs").readFileSync("/Users/mac/.cursor/mcp.json", "utf8"));
JSON.parse(require("fs").readFileSync("/Users/mac/codespace/supply-hub/.cursor/mcp.json", "utf8"));
console.log("Both Cursor/Antigravity mcp.json files are valid.");
'
```
预期输出：`Both Cursor/Antigravity mcp.json files are valid.`

---

### Task 6: 联调全体验收与最终文档归档

**Files:**
- Create: `docs/superpowers/plans/2026-10-25-zentao-mcp-integration.md`
- Modify: `docs/集成测试.md`

- [x] **Step 1: 运行多智能体 MCP 连通性综合验收脚本**

编写并执行一次自检脚本，验证所有 5 处配置中指定的命令与环境能够在当前系统顺利启动并响应 JSON-RPC 协议：

```bash
node -e '
const { spawn } = require("child_process");
const proc = spawn("npx", ["-y", "@wudidada/zentao-mcp-server"], {
  env: {
    ...process.env,
    ZENTAO_BASE_URL: "http://106.14.116.120:8080/api.php/v1",
    ZENTAO_ACCOUNT: "zhangwenyun",
    ZENTAO_PASSWORD: "Aa123456",
    ZENTAO_HTTP_BACKEND: "curl",
    LOG_LEVEL: "warn"
  }
});
let output = "";
proc.stdout.on("data", d => output += d.toString());
proc.stdin.write(JSON.stringify({ jsonrpc: "2.0", id: 1, method: "initialize", params: { protocolVersion: "2024-11-05", capabilities: {}, clientInfo: { name: "test", version: "1.0.0" } } }) + "\n");
setTimeout(() => {
  proc.stdin.write(JSON.stringify({ jsonrpc: "2.0", id: 2, method: "tools/call", params: { name: "getMyBugs", arguments: {} } }) + "\n");
}, 1500);
setTimeout(() => {
  proc.kill();
  if (output.includes("【分销商管理】未按spu返回商品")) {
    console.log("SUCCESS: ZenTao MCP server perfectly fetched real bug list!");
  } else {
    console.error("FAIL: output does not contain expected bug data. Output was:", output);
    process.exit(1);
  }
}, 4000);
'
```
预期输出：`SUCCESS: ZenTao MCP server perfectly fetched real bug list!`

- [x] **Step 2: 更新 `docs/集成测试.md` 记录本次禅道 MCP 联调状态**

在 `docs/集成测试.md` 中记录本次 5 大智能体的集成测试配置与验证结论。

- [x] **Step 3: 提交代码与实施记录**

```bash
git add docs/superpowers/plans/2026-10-25-zentao-mcp-integration.md docs/集成测试.md .cursor/mcp.json
git commit -m "feat: 完成禅道 MCP 服务在 5 大编程智能体中的集成与配置"
```
