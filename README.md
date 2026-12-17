# 校园图书馆 / Campus Library — 读者服务门户

> 本 README 默认中文；English version available in [README.en.md](README.en.md).
>
> 架构决策与 API 说明见 [docs/](docs/)。

**校园图书馆 / Campus Library** —— 面向师生的图书馆服务门户 / A library service portal for faculty and students

一个基于 Java 的登录/注册 Servlet 应用（Jakarta Servlet 6.0，Tomcat 10），后端使用 MariaDB 11，
可通过 **docker-compose** 或 **podman kube play** 容器化部署。界面采用暖纸色 + 图书馆绿的书卷主题，
衬线展示字体与馆藏卡片式品牌标记。

## 功能特性

- 登录表单（`web/index.html`）+ 登录 Servlet（`/login`），校验 MariaDB 中的用户
- 注册表单（`web/register.html`）+ 注册 Servlet（`/register`），服务端执行 NIST 800-63B 对齐的密码策略（≥8 字符、拒绝常见弱密码、无组合规则、无 72 字节上限）并以 BCrypt 哈希存储（超长密码先做 SHA-256 预哈希）
- 登录成功后的读者主页（`/home.html`，由 `HomeServlet` 服务端渲染，`AuthFilter` 强制登录）
- 统一错误页（`web/error.html`，由 `web/WEB-INF/web.xml` 映射 404 / 500 / 未捕获异常）
- Maven WAR 构建（`target/ROOT.war`，部署为 Tomcat 10 的 `/`）
- 两个镜像：应用（`Dockerfile`，Tomcat + headless JRE 21）与数据库（`Dockerfile.db`，MariaDB 11 + 初始化 schema）
- 两条等效的部署路径：`docker-compose.yml` 与 `pod.yaml`
- CI：GitHub Actions 构建应用镜像并推送到 GHCR

## 日志 / Logging

应用使用 SLF4J + logback 输出**结构化 JSON 日志**（每行一个 JSON 对象，含 `event`、`username`、`client_ip`、`error_code` 等字段），认证事件（登录成功/失败、账号锁定、登出、CSRF 校验失败、注册）均带客户端 IP，可供后续限流使用。配置见 `src/main/resources/logback.xml`。

## 界面 / 设计

全部静态资源统一放在 `web/` 下，WAR 的 webcontent 根即 `web/`（见 `pom.xml` 的 `warSourceDirectory`）：

```
web/
├── index.html register.html home.html error.html   # 4 个页面（登录 / 注册 / 读者主页 / 错误）
├── favicon.ico                                     # 站点图标
├── css/main.css                                    # 页面样式（暖纸 + 图书馆绿）
├── assets/system.css                               # 设计系统基础样式
├── assets/motion.css / motion.js                   # 入场与微动效
└── WEB-INF/web.xml                                 # 错误页映射
```

**主题**：暖纸底色（`#f3ede0`）、图书馆绿主色、衬线展示字体、馆藏卡片与书脊装饰；品牌标记为一本翻开的书
（“校园图书馆 / Campus Library”）。

## 仓库结构

```
group-work/
├── src/groupwork/auth/    # Servlet（LoginServlet、RegisterServlet）
├── src/groupwork/db/      # 数据库辅助类（Dao）
├── web/                   # 4 个页面 + css/ + assets/（设计套件）+ favicon.ico + WEB-INF/web.xml
├── db/schema.sql          # 幂等 schema（不预置任何登录账号；首个账号经 /register 创建）
├── Dockerfile             # 应用镜像：Maven 构建 → Tomcat 10 + headless JRE 21
├── Dockerfile.db          # 数据库镜像：mariadb:11 + db/schema.sql
├── docker-compose.yml     # db + app，健康检查，DB_URL=jdbc:mariadb://db:3306/groupwork
├── pod.yaml               # podman 原生等效配置（Pod 规范；podman kube play 不支持 startup/readiness probe）
├── entrypoint.sh          # 容器入口：导出 DB 环境变量，等待 DB（可选），exec catalina.sh run
├── .env.example           # 环境变量模板（compose CLI 会读取 .env 做 ${VAR} 插值）
├── .dockerignore          # 构建上下文排除项
├── pom.xml                # Maven（war，Java 21，jakarta.servlet-api，mariadb-java-client，jbcrypt）
├── podman.md              # Podman 使用说明（中文）
└── .github/workflows/build.yml   # 构建并推送到 GHCR（push 到 main + 每日定时）
```

> **`target/` 是 Maven 构建产物目录，请勿提交到版本库、也不要作为静态目录对外提供。**
> 其中的 `ROOT/`、`ROOT.war` 可能是过期的旧构建。部署请用 `Dockerfile` 现场构建，或在本地执行
> `mvn clean package` 重新生成后再使用。

## 前置要求

- **本地构建：** Java 21（JDK）与 Maven 3.9+
- **容器化运行：** Docker（含 `docker compose`）**或** Podman（含 `podman kube play`）

## 本地构建（非容器）

```sh
mvn clean package  # -> target/ROOT.war（及解压后的 target/ROOT）
```

应用在**运行**时通过 Tomcat 的 **JNDI DataSource**（容器管理的连接池）连接**外部** MariaDB，
不再每次请求调用 `DriverManager`。连接参数写在 `web/META-INF/context.xml` 的
`<Resource name="jdbc/groupwork">` 中（开发默认值见下）；`src/groupwork/db/Dao.java`
只做一次 `java:comp/env/jdbc/groupwork` 查找并缓存，SQL 仍然全部参数化。

`DB_URL` / `DB_USER` / `DB_PASSWORD` 仍由容器入口 `entrypoint.sh` 用于“等待数据库端口”
（`mvn package` 本身不需要它们，以下为默认值）：

```sh
export DB_URL="jdbc:mariadb://127.0.0.1:3306/groupwork"
export DB_USER="groupwork"
export DB_PASSWORD="groupwork_pw"
```

**生产环境覆盖连接参数（仅适用于裸 Tomcat / 非容器部署）：** JNDI 资源无法读取环境变量。
非容器部署时，请用宿主机级的 `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml` 重新声明同一个
`<Resource name="jdbc/groupwork">`（Tomcat 优先使用它，而不是 WAR 内的 `META-INF/context.xml`），
填入真实的 `url` / `username` / `password`。不要把真实密码提交到 WAR 或版本库。例如：

```xml
<!-- $CATALINA_BASE/conf/Catalina/localhost/ROOT.xml -->
<Context>
    <Resource name="jdbc/groupwork" auth="Container"
              type="javax.sql.DataSource"
              driverClassName="org.mariadb.jdbc.Driver"
              url="jdbc:mariadb://db:3306/groupwork"
              username="groupwork" password="REAL_PASSWORD"
              maxTotal="10" maxIdle="5" maxWaitMillis="5000"/>
</Context>
```

> 注意：WAR 内的默认 `url` 是 `localhost:3306`，适用于本机 Tomcat。**容器部署无需手动创建
> `ROOT.xml`**：`docker-compose.yml` 与 `pod.yaml` 都设置了 `DB_JNDI_RESOURCE=1`，`entrypoint.sh`
> 会在启动 Tomcat 前根据 `DB_URL` / `DB_USER` / `DB_PASSWORD` 自动生成
> `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml`（compose 的 host 为 `db`，Podman 为 Pod 内
> `127.0.0.1`）。只有裸 Tomcat 部署才需要按上面的 XML 手动覆盖。

应用需要一个包含 `users` 表的 `groupwork` 数据库，可用 `db/schema.sql` 初始化：

```sh
mariadb -u root -p < db/schema.sql
```

然后将 `target/ROOT.war` 部署到本地 Tomcat 10，并打开 <http://localhost:8080/>。

## 使用 Docker 运行（compose）

```sh
docker compose up -d --build
# schema.sql 不预置任何登录账号。首次部署先注册一个账号（密码自选，须满足
# NIST 800-63B 策略），再用它登录。/register 与 /login 都会校验 CSRF，
# token 由服务端渲染进页面（<!--CSRF--> 标记），所以先 GET 页面并用 cookie
# jar 保存会话 Cookie，再从页面提取隐藏的 csrf 值，再带二者 POST：
BASE=http://localhost:8080
JAR=$(mktemp)
CSRF=$(curl -s -c "$JAR" "$BASE/register.html" | sed -n 's/.*name="csrf" value="\([^"]*\)".*/\1/p')

curl -i -b "$JAR" -c "$JAR" \
  --data-urlencode "username=alice" \
  --data-urlencode "password=Choose-A-Strong-Secret-123" \
  --data-urlencode "confirm_password=Choose-A-Strong-Secret-123" \
  --data-urlencode "csrf=$CSRF" \
  "$BASE/register"
# 预期：302 Location: /index.html?registered=1

CSRF=$(curl -s -b "$JAR" -c "$JAR" "$BASE/index.html" | sed -n 's/.*name="csrf" value="\([^"]*\)".*/\1/p')
curl -i -b "$JAR" -c "$JAR" -L \
  --data-urlencode "username=alice" \
  --data-urlencode "password=Choose-A-Strong-Secret-123" \
  --data-urlencode "csrf=$CSRF" \
  "$BASE/login"
# 预期：先 302 Location: /home.html，跟随重定向后 200 且页面显示 alice
# 整个冒烟测试只有 4 个请求，远低于 RateLimitFilter 每 IP 突增上限（10）。
# 会话 Cookie 为 SameSite=Lax（见 web/META-INF/context.xml）；这里所有请求
# 同源，curl 的 cookie jar 会正常携带，无需额外处理。
```

清理：

```sh
docker compose down        # 加 -v 可同时删除 db-data 数据卷
```

**数据库凭据**来自 `docker-compose.yml`（及 `Dockerfile.db`）：数据库/用户 `groupwork`，密码 `groupwork_pw`。**schema.sql 不再预置任何登录账号**（旧版本内置的 `admin` / `ChangeMe-Strong-2026!` 已移除，避免部署自带公开已知凭据）；首个账号请通过 `/register` 创建，或由一次性迁移写入 BCrypt 哈希。`docker-compose.yml` 通过 `${VAR}` 从 `.env` 读取数据库/应用密码：先 `cp .env.example .env`（默认值可直接开发），生产环境请修改 `.env` 后不再回填真实密码到版本库。数据库端口映射为宿主机 **3307**（`3307:3306`），本机客户端可连 `localhost:3307`。

## 使用 Podman 运行（kube play）

```sh
podman build -f Dockerfile    -t groupwork-app:latest .
podman build -f Dockerfile.db -t groupwork-db:latest .
podman kube play pod.yaml
```

清理：

```sh
podman kube down pod.yaml
```

Pod 没有 `depends_on`；`podman kube play` 仅支持 `livenessProbe`（`startupProbe` / `readinessProbe` 会被静默丢弃），因此 `pod.yaml` 不声明探针，数据库就绪由应用侧处理：`app` 容器设置 `WAIT_FOR_DB=1`，且应用镜像安装了 `netcat-openbsd`，`entrypoint.sh` 的 `nc` 探测会在启动 Tomcat 前真正等待 DB 端口。数据库在 **Pod 内部** 通过 `127.0.0.1:3306` 访问（容器共享 Pod 网络命名空间），因此 `pod.yaml` 设置 `DB_URL=jdbc:mariadb://127.0.0.1:3306/groupwork`，与 compose 的服务名 `db` 不同。Podman 的 `db-data` 卷使用 `persistentVolumeClaim`（`claimName: groupwork-db-data`）：`podman kube play` 会把它落成 Podman 管理的命名卷，rootless 用户无需 sudo、无需预建目录或改路径，开箱即用；数据在 Pod 停止或 `podman kube down` 后仍保留，只有 `podman volume rm groupwork-db-data` 才会清除（`podman volume ls` 可查看）。生产/真实 k8s 可改用 `hostPath`（如 root 属主 `/var/lib/groupwork/db-data`，需 sudo）或真实 PV/PVC，详见 `podman.md`。

## 配置

| 变量           | 默认值                                        | 使用方        | 说明                              |
|----------------|-----------------------------------------------|---------------|-----------------------------------|
| `DB_URL`       | `jdbc:mariadb://127.0.0.1:3306/groupwork`     | 容器入口 / JNDI | 既用于 `entrypoint.sh` 等待 DB 端口，也用于生成 JNDI `ROOT.xml` 的 `url`（compose 设为 `db:3306`，Podman 设为 `127.0.0.1:3306`） |
| `DB_NAME`      | `groupwork`                                   | 信息性        | 由 `entrypoint.sh` 导出；应用与数据库镜像均不读取 |
| `DB_USER`      | `groupwork`（compose 中来自 `.env`）          | 容器入口 / 数据库 / JNDI | MariaDB 应用用户；JNDI 覆盖中的 `username`；compose 用 `${DB_USER:?}` / `${MARIADB_USER:?}` 插值 |
| `DB_PASSWORD`  | `groupwork_pw`（compose 中来自 `.env`）       | 容器入口 / 数据库 / JNDI | MariaDB 应用用户密码；JNDI 覆盖中的 `password`；compose 用 `${DB_PASSWORD:?}` / `${MARIADB_PASSWORD:?}` 插值，未设置 `.env` 会报错 |
| `DB_JNDI_RESOURCE` | `1`（compose / pod.yaml），未设置时关闭    | 容器入口      | 设为 `1` 时 `entrypoint.sh` 生成 `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml` JNDI 覆盖；裸 `docker run` / `podman run` 无需设置（沿用 WAR 内 `context.xml`） |
| `CATALINA_BASE` | `/etc/tomcat10`（镜像 ENV）                 | Tomcat / 容器入口 | ROOT.xml 生成位置；compose / pod.yaml 显式设置以与 Dockerfile 保持一致 |
| `WAIT_FOR_DB`  | `1`（compose / pod.yaml），未设置时为不等待   | 容器入口      | 设为 `1` 时启动 Tomcat 前先用 `nc` 等待 DB 端口；独立 `docker run` / `podman run` 需自行设置 |

`docker compose` 把数据库端口映射为宿主机 `3307`（`3307:3306`），本机数据库客户端可连 `localhost:3307`；容器之间仍通过服务名 `db:3306` 通信。Compose CLI 会读取 `.env` 用于 `${VAR}` 插值：`docker-compose.yml` 的数据库/应用密码均为 `${VAR:?…}` 引用，因此请先 `cp .env.example .env`；`.env.example` 自带可用的开发默认值。

## 测试 / Testing

Maven 测试套件（`mvn test`）覆盖认证相关代码：

- **单元测试**（无需容器，始终运行）：`PasswordPolicyTest` 覆盖全部密码规则
  （最小长度、NUL/纯空白拒绝、泄露密码名单大小写不敏感、BCrypt 72 字节预哈希边界）；
  `UserDAOUnitTest` 使用 Mockito 校验 DAO 的 SQL 与锁定计数逻辑。
- **集成测试**（Testcontainers，需要 Docker）：`UserDAOIT` 在 Testcontainers 拉起的
  真实 MariaDB 上验证 DAO —— 插入/查询、重复用户名拒绝、N 次失败后锁定、计数重置。
  该类**依赖容器**：没有 Docker 守护进程时通过 JUnit assumption 跳过（不会判为失败）。
  CI 有 Docker 会运行；本机可能没有。
- **Servlet 级认证流程测试**为已记录的 TODO（`AuthFlowServletIT`，已禁用）——
  需要反射注入 DAO 或内嵌 Servlet 容器。

使用便携工具链运行：

```sh
mvn -o clean test -DfailIfNoTests=false
```

基于容器的测试需要 Docker（Testcontainers 拉取 `mariadb:11`）；纯单元测试不需要。

## CI

`.github/workflows/build.yml` 在每次 push 到 `main` 以及每日定时任务（`0 2 * * *`）时构建应用镜像并推送到 GHCR：

```
ghcr.io/abitorae/group-work:latest
```

## 功能路线图 / Roadmap

> 当前门户能做什么、最大的缺口是什么：`loans` 表在代码里是**只读**的——`LoanDAO` 只有查询方法，从不插入或更新——因此门户展示的借阅记录只能来自 schema 种子数据，读者永远无法真正借书、还书或续借，而界面文案已经承诺了“续借”。

**MUST（门户尚不能流通图书）**

1. **借书流程**。读者能看到可借副本却无法借阅；借阅行只来自 schema 种子。新增 `CheckoutServlet`、`LoanDAO` 插入（含 `due_date` 与“单活跃借阅”守卫）、递减 `books.available_count`、主页行、i18n 键。中等。
2. **还书流程**。`returned_at` 已存在但无人写入，可借数量永不恢复。`LoanDAO` 更新 + 还书 Servlet、递增 `available_count`。小-中，依赖 1。
3. **续借**。界面已承诺但无代码。`LoanDAO` 更新 `due_date`，带“未逾期且仅一次”守卫。小，依赖 1。
4. **逾期处理**。`due_date` 只展示从不评估；逾期借阅无状态显示，续借也不被阻止。小，依赖 1。
5. **邮箱密码重置**。`users.email` 从不采集，也没有找回路径。注册加邮箱字段、带 token 的重置 Servlet、SMTP 依赖。中，与 11 共享邮件基础设施。

**SHOULD**

6. **缺货图书的预约/预留**。新增 `holds` 表与 `HoldDAO`。大，依赖 1。
7. **图书详情页**（封面、ISBN、馆藏）。新增 `BookServlet` + 图书页、`CatalogDAO` 查询、`cover_url` 列。中。
8. **搜索分页与主题分面**；当前搜索固定 50 行、无 offset。中。
9. **ISBN 精确查询**；唯一的 `isbn` 列已播种但搜索从不匹配。小。
10. **活动报名（含容量）**。新增 `event_registrations` 表与 `capacity` 列。中。
11. **通知渠道**（先站内、后邮件）。新增 `notifications` 表与主页角标。中-大，依赖 4、6、10。
12. **管理员/馆员控制台**（加书、建活动、处理还书）+ 操作审计日志。当前未使用的 `role` 列正是其天然消费者。大，依赖 1 和 2。
13. **健康/就绪端点**；`podman kube play` 会丢弃 Kubernetes 探针。小。
14. **Content-Security-Policy 响应头**；目前仅被应移到外部文件的内联脚本阻塞。中。
15. **会话加固**：显式超时、绝对上限、TLS 终结处的 Secure 标志。小。
16. **针对课堂时间突发流量、25 连接池的负载测试**。小。

**NICE TO HAVE**

17. **馆员的 TOTP 双因素认证**（待管理控制台就绪）。中，依赖 12。
18. **由已还借阅推导的阅读历史**。小，依赖 2。
19. **个人资料页**，让闲置的 `display_name` 与 `email` 列有消费者。小-中，依赖 5。
20. **指标端点与结构化日志投递**，让运维能看到连接池耗尽与突发延迟。中，依赖 13。

**已否决（一行一条）**：REST/JSON API 层（ADR 0002 在此规模拒绝框架，且无外部消费者）；英文 i18n 切换（`web/assets/i18n.js` 已完成）；全文检索引擎如 Elasticsearch（此规模下索引化 LIKE + 分页已足够）；罚款/费用（本仓库无计费渠道）；外部封面图 API（经管理控制台填充 `cover_url` 列更简单）；Secure cookie 标志（为纯 HTTP 开发工具链有意关闭，见 `web/META-INF/context.xml`）。

**矛盾说明**：早前审计称未使用的 `role` 列已被移除，但 `db/schema.sql` 仍声明它；条目 12 是它的天然消费者，否则应在迁移中删除。（已对照当前 `db/schema.sql` 核实：`role` 列仍在。）

**参考**：流通与 OPAC 行为参考 Koha 流通与 OPAC 手册；认证与会话加固参考 OWASP 认证与会话管理速查表。

## 说明 / 已知不足

- 密码使用 **BCrypt** 哈希存储（`cost=10`）；旧版本遗留的明文行会在首次成功登录时自动升级为哈希，无需手动迁移。
- 数据库连接使用 **JNDI DataSource 连接池**（Tomcat DBCP2，`maxTotal=10`），不再是每次请求新建 `DriverManager` 连接。连接参数在 `web/META-INF/context.xml`；容器部署（compose / podman）由 `entrypoint.sh` 在 `DB_JNDI_RESOURCE=1` 时自动生成 `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml` 覆盖，裸 Tomcat 部署才需手动创建。
- `web/WEB-INF/web.xml` 仅声明错误页（Servlet 通过 `@WebServlet` 注册）。
- `home.html` 是受 `AuthFilter` 保护的读者主页，由 `HomeServlet` 服务端渲染：从会话读取用户名（不再通过 URL 参数传递），提供馆藏检索（`?q=`）、我的借阅与近期活动；未登录访问会被重定向到 `/index.html?auth=required`。
- `target/` 不应提交或被直接对外提供（见上文说明）。
