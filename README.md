# 多店账务统计系统

面向多店铺电商公司的账务数据平台：员工批量上传 ZIP/CSV/XLSX，Java 自动解析入库，管理员核对批次与员工业绩，老板查看经营看板和 AI 问数。

> 仓库只包含源码、SQL、部署脚本和配置样例。  
> 数据库、上传文件、备份、jar、导入的 SQLite 和真实 `.env` 均未提交。

## 技术栈

- Java 21 + Spring Boot 3.3 + Spring Security + Spring Data JPA + Thymeleaf
- PostgreSQL 18（Flyway 管理表结构）
- Python 3.12 + FastAPI/HTTP 服务（L2 AI Agent）
- Electron 31（可选桌面客户端）
- Maven、PowerShell / Bash 部署脚本

## 主要功能

- 员工一次上传多个店铺 ZIP；ZIP 内支持 CSV / XLSX / XLS
- 按外层 ZIP 名/目录识别店铺，预览确认后入库
- 文件哈希重复提示、表头检查、同店同月已有数据提醒
- 批次状态：`PENDING`、`PARSING`、`APPROVED`、`REJECTED`、`CONFLICT`、`REPLACED`、`REVOKED`
- 员工当天撤回自己的批次；管理员任意时间撤销；源文件同步删除，审计保留
- 员工每日个人业绩手工录入（任意店铺、任意日期，不做员工排名）
- 管理员批次筛选、缺数店铺、经营异常工作台、员工业绩、审计
- 老板只读看板：月度 KPI、趋势、结构、店铺排名、流水明细、AI 问数
- 流水明细支持按明细类型分布汇总、展开订单号/时间/店铺、逐条明细分页
- AI Agent 只读 PostgreSQL，工具调用可追踪，不直接执行写操作

## 目录

```text
ledger-java/       Spring Boot 主系统
l2-agent/          Python AI Agent / 数据分析服务
desktop/client/    Electron 客户端源码
bench/             131 店评测基准与测试脚本
db/                PostgreSQL 语义层 SQL
deploy-cloud/      Linux 云服务器部署脚本
docs/              设计与运维文档
.github/           CI
```

## 本地启动

### 1. 准备

```text
Java 21
Maven 3.9+
PostgreSQL 18，端口 5433
Python 3.12
```

### 2. 环境变量

```bash
cp .env.example .env
```

填写自己的 DeepSeek Key；不要提交 `.env`。

数据库连接使用：

```text
DB_PASSWORD=你的数据库密码
```

生产配置见：

```text
ledger-java/src/main/resources/application-prod.properties
```

默认开发配置中的 `admin123 / 123456 / viewer123` **只用于本地演示**，正式环境必须修改。

### 3. 数据库

创建数据库和角色后启动应用，Flyway 会自动执行迁移：

```bash
cd ledger-java
mvn spring-boot:run -Dspring-boot.run.profiles=prod
```

访问：

```text
http://127.0.0.1:8080/login
```

### 4. L2 Agent

```bash
cd l2-agent
cp .env.example .env
python app/server.py --no-browser
```

默认端口：

```text
8787
```

### 5. 桌面客户端（可选）

```bash
cd desktop/client
pnpm install
pnpm start
```

## 测试

```bash
cd ledger-java
mvn test
```

评测基准：

```bash
python bench/gen_bench.py --scale smoke --out bench/data/bench_smoke.db --force
python bench/apply_semantic.py bench/data/bench_smoke.db
python bench/run_bench.py --db bench/data/bench_smoke.db --mode rule --phase 3
```

## 安全说明

- 不要提交 `.env`、数据库文件、上传文件、备份、日志、jar/zip。
- 生产环境请修改所有默认密码。
- 数据库端口 `5433`、L2 端口 `8787` 只应监听本机。
- 对外只开放 `8080`，并建议放在 HTTPS 反向代理后。
- 真实 API Key 一旦进入 Git 历史，需要立即在服务商后台吊销并重新生成。

## 数据与隐私

本仓库不包含生产数据。`bench/` 中的评测数据为脱敏/合成数据；请勿把真实订单、店铺、员工信息提交到公开仓库。

## 文档

- [ledger-java/README.md](ledger-java/README.md)
- [l2-agent/README.md](l2-agent/README.md)
- [deploy-cloud/README.md](deploy-cloud/README.md)
- [docs/01-总体设计方案.md](docs/01-总体设计方案.md)
- [docs/02-数据模型与指标口径.md](docs/02-数据模型与指标口径.md)
