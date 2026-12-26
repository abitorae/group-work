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
- 登录成功后的读者主页（`/home.html`，由 `HomeServlet` 服务端渲染，`AuthFilter` 强制登录）；支持馆藏检索、主题/著者分面、仅可借筛选与分页（默认每页 20 条）
- 借阅流通（`/loan`）：借书、还书、续借与逾期状态；`LoanRecord.isOverdue()` 驱动主页逾期展示，逾期借阅禁止续借
- 预约/预留：缺货图书可排队（`HoldDAO`，`holds` 表），`/loan` 提供 `hold` / `release_hold` 动作
- 图书详情页（`/book`）：馆藏信息、可借状态、相关馆藏以及借阅/预约入口
- ISBN 精确查询（`/isbn`）：命中后跳转到图书详情页
- 活动报名（`/event`，含容量、报名与取消报名）
- 阅读历史（`/history`）：由已归还借阅推导，按归还时间倒序、分页展示
- 个人资料（`/profile`）：自助更新显示名称与邮箱，读者编号只取自会话，仅本人可见
- 站内通知（`/notifications`）：逾期提醒、预约可取与报名确认，主页导航显示未读角标
- 按用户名申请密码重置（尚未接入邮件发送）（`/reset` 与 `/reset/confirm`，单次 30 分钟 token）
- 中英文切换（`web/assets/i18n.js`）、每 IP 限流（`RateLimitFilter`）与安全响应头（`SecurityHeadersFilter`）
- 登出（`/logout`）
- 统一错误页（`web/error.html`，由 `web/WEB-INF/web.xml` 映射 404 / 500 / 未捕获异常）
- Maven WAR 构建（`target/ROOT.war`，部署为 Tomcat 10 的 `/`）
- 两个镜像：应用（`Dockerfile`，Tomcat + headless JRE 21）与数据库（`Dockerfile.db`，MariaDB 11 + 初始化 schema）
- 两条等效的部署路径：`docker-compose.yml` 与 `pod.yaml`
- CI：GitHub Actions 运行测试、构建两个镜像、Trivy 扫描、生成 SBOM 并推送 GHCR（详见下文）

## 日志 / Logging

应用使用 SLF4J + logback 输出**结构化 JSON 日志**（每行一个 JSON 对象，含 `event`、`username`、`client_ip`、`error_code` 等字段），认证事件（登录成功/失败、账号锁定、登出、CSRF 校验失败、注册）均带客户端 IP，可供后续限流使用。配置见 `src/main/resources/logback.xml`。

## 界面 / 设计

全部静态资源统一放在 `web/` 下，WAR 的 webcontent 根即 `web/`（见 `pom.xml` 的 `warSourceDirectory`）：

```
web/
├── index.html                    # 登录页（CSRF 由 CsrfTokenPageServlet 注入）
├── register.html                 # 注册页（含邮箱字段）
├── reset.html                    # 申请密码重置
├── reset_confirm.html            # 设置新密码（token 来自重置链接）
├── home.html                     # 读者主页（HomeServlet 服务端渲染）
├── book.html                     # 图书详情页（BookServlet 服务端渲染）
├── history.html                  # 阅读历史（HistoryServlet 服务端渲染）
├── profile.html                  # 个人资料（ProfileServlet 服务端渲染）
├── notifications.html            # 站内通知（NotificationsServlet 服务端渲染）
├── error.html                    # 统一错误页（404 / 500 / 未捕获异常）
├── favicon.ico                   # 站点图标
├── css/main.css                  # 页面样式（暖纸 + 图书馆绿）
├── assets/system.css             # 设计系统基础样式
├── assets/motion.css / motion.js # 入场与微动效
├── assets/enter.js + *.{login,register,reset,reset_confirm}.js # 无内联脚本（CSP 兼容）
├── assets/i18n.js                # 中英文文案切换（localStorage + langchange 事件）
├── META-INF/context.xml          # Tomcat 上下文：SameSite Cookie + JNDI DataSource
└── WEB-INF/web.xml               # 错误页映射 + session-config + SecurityHeadersFilter / RateLimitFilter 声明
```

`index.html`、`register.html`、`reset.html`、`reset_confirm.html` 由 `CsrfTokenPageServlet` 在服务端渲染 CSRF token；`home.html`、`book.html`、`history.html`、`profile.html`、`notifications.html` 分别由对应 Servlet 服务端渲染；其余静态资源由容器直接提供。

**主题**：暖纸底色（`#f3ede0`）、图书馆绿主色、衬线展示字体、馆藏卡片与书脊装饰；品牌标记为一本翻开的书
（“校园图书馆 / Campus Library”）。

## 仓库结构

```
group-work/
├── src/groupwork/auth/     # LoginServlet、RegisterServlet、LogoutServlet、ResetPasswordRequestServlet、ResetPasswordServlet、Csrf、CsrfTokenPageServlet、AuthFilter、ClientIp、PasswordPolicy、MailConfig、ResetToken
├── src/groupwork/db/       # Dao、UserDAO、CatalogDAO、LoanDAO、HoldDAO、EventDAO、NotificationDAO
├── src/groupwork/home/     # HomeServlet、BookServlet、IsbnServlet、LoanServlet、EventServlet、HistoryServlet、ProfileServlet、NotificationsServlet、Isbn
├── src/groupwork/health/   # HealthServlet（/healthz、/readyz）
├── src/groupwork/security/ # SecurityHeadersFilter（含 CSP）、SessionAgeFilter、RateLimitFilter
├── src/test/java/          # 26 个测试类（单元测试 + Testcontainers 集成测试）
├── src/main/resources/     # logback.xml + breached-passwords.txt
├── web/                    # 10 个页面 + css/ + assets/ + favicon.ico + META-INF/context.xml + WEB-INF/web.xml
├── db/schema.sql           # 幂等 schema（users / books / loans / events / holds / event_rsvps / password_reset_tokens / notifications；不预置任何登录账号，首个账号经 /register 创建）
├── db/schema.cnf           # 数据库客户端初始化配置（UTF-8）
├── docs/adr/               # 架构决策记录 0001–0004
├── docs/api.md             # HTTP 端点参考
├── README.en.md            # 英文版 README（与本文事实一致）
├── Dockerfile              # 应用镜像：Maven 构建 → Tomcat 10 + headless JRE 21
├── Dockerfile.db           # 数据库镜像：mariadb:11 + db/schema.sql
├── docker-compose.yml      # db + app，健康检查，DB_URL=jdbc:mariadb://db:3306/groupwork
├── pod.yaml                # podman 原生等效配置（Pod 规范；podman kube play 不支持 startup/readiness probe）
├── entrypoint.sh           # 容器入口：导出 DB 环境变量，等待 DB（可选），生成 JNDI ROOT.xml，exec catalina.sh run
├── .env.example            # 环境变量模板（compose CLI 会读取 .env 做 ${VAR} 插值）
├── .dockerignore           # 构建上下文排除项
├── pom.xml                 # Maven（war，Java 21，jakarta.servlet-api，mariadb-java-client，jbcrypt，logback/logstash JSON 日志，Jackson BOM；测试 JUnit 5 / Mockito / Testcontainers）
├── podman.md               # Podman 使用说明（中文）
└── .github/workflows/build.yml   # 测试、构建、Trivy 扫描、SBOM、推送 GHCR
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
              maxTotal="25" maxIdle="5" maxWaitMillis="5000"
              removeAbandonedOnBorrow="true" removeAbandonedTimeout="60"
              logAbandoned="true"/>
</Context>
```

> 注意：WAR 内的默认 `url` 是 `localhost:3306`，适用于本机 Tomcat。**容器部署无需手动创建
> `ROOT.xml`**：`docker-compose.yml` 与 `pod.yaml` 都设置了 `DB_JNDI_RESOURCE=1`，`entrypoint.sh`
> 会在启动 Tomcat 前根据 `DB_URL` / `DB_USER` / `DB_PASSWORD` 自动生成
> `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml`（compose 的 host 为 `db`，Podman 为 Pod 内
> `127.0.0.1`）。只有裸 Tomcat 部署才需要按上面的 XML 手动覆盖。

应用需要一个 `groupwork` 数据库（`users`、`books`、`loans`、`events`、`holds`、`event_rsvps`、`password_reset_tokens` 等表），可用 `db/schema.sql` 初始化：

```sh
mariadb -u root -p < db/schema.sql
```

然后将 `target/ROOT.war` 部署到本地 Tomcat 10，并打开 <http://localhost:8080/>。

## 使用 Docker 运行（compose）

```sh
cp .env.example .env
docker compose up -d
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

`docker-compose.yml` 的两个服务只声明 `image:` 并设置 `pull_policy: always`，因此 `docker compose up -d` 会直接拉取 GHCR 镜像；`--build` 没有效果。如需本地构建，请给两个服务加上 `build:`，或手动执行 `docker build -t ghcr.io/abitorae/group-work:latest .` 与 `docker build -f Dockerfile.db -t ghcr.io/abitorae/group-work-db:latest .` 后再 `docker compose up -d`。

清理：

```sh
docker compose down        # 加 -v 可同时删除 db-data 数据卷
```

**数据库凭据**来自 `docker-compose.yml`（及 `Dockerfile.db`）：数据库/用户 `groupwork`，密码 `groupwork_pw`。**schema.sql 不再预置任何登录账号**（旧版本内置的 `admin` / `ChangeMe-Strong-2026!` 已移除，避免部署自带公开已知凭据）；首个账号请通过 `/register` 创建，然后用特权脚本 `db/bootstrap_staff.sql`（见下文）一次性提升该账号。后续角色调整使用同样受控且带白名单的 `db/manage_role.sql`；公开注册永远只创建 `reader`。`docker-compose.yml` 通过 `${VAR}` 从 `.env` 读取数据库/应用密码：先 `cp .env.example .env`（默认值可直接开发），生产环境请修改 `.env` 后不再回填真实密码到版本库。数据库端口映射为宿主机 **3307**（`3307:3306`），本机客户端可连 `localhost:3307`。

### 首个馆员账号

核实已注册的用户名及其所有者。在仓库根目录用有权限的账号进入 `mariadb groupwork`，
替换示例用户名后执行前两行。只有尚无馆员或管理员时，才能将一名读者提升为首个馆员。
后两行仅用于后续角色调整（`reader`、`staff`、`admin`）。检查是否变更了恰好一行。
角色保存在会话中，提权后请重新登录，降权时请使旧会话失效。

```sql
SET @bootstrap_username = 'first_librarian';
SOURCE db/bootstrap_staff.sql

SET @role_username = 'another_librarian', @new_role = 'staff';
SOURCE db/manage_role.sql
```

## 使用 Podman 运行（kube play）

```sh
podman kube play pod.yaml   # 直接拉取 pod.yaml 中声明的 GHCR 镜像
```

`pod.yaml` 引用的镜像名是 `ghcr.io/abitorae/group-work:latest` 与 `ghcr.io/abitorae/group-work-db:latest`，因此无需本地构建。若要使用本地构建的镜像，请先按这两个名字打标签（`podman build -f Dockerfile -t ghcr.io/abitorae/group-work:latest .` 和 `podman build -f Dockerfile.db -t ghcr.io/abitorae/group-work-db:latest .`），再执行 `podman kube play pod.yaml`；否则本地标签不会被引用。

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
| `MARIADB_USER` | `groupwork`（来自 `.env`）                    | 数据库（compose） | 仅 compose 的 db 服务使用；`${MARIADB_USER:?}` 未设置会报错 |
| `MARIADB_PASSWORD` | `groupwork_pw`（来自 `.env`）             | 数据库（compose） | 仅 compose 的 db 服务使用；`${MARIADB_PASSWORD:?}` 未设置会报错 |
| `MARIADB_ROOT_PASSWORD` | `root_pw`（来自 `.env`）              | 数据库（compose） | 仅 compose 的 db 服务使用；MariaDB root 密码；`${MARIADB_ROOT_PASSWORD:?}` 未设置会报错 |
| `DB_JNDI_RESOURCE` | `1`（compose / pod.yaml），未设置时关闭    | 容器入口      | 设为 `1` 时 `entrypoint.sh` 生成 `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml` JNDI 覆盖；裸 `docker run` / `podman run` 无需设置（沿用 WAR 内 `context.xml`） |
| `CATALINA_BASE` | `/etc/tomcat10`（镜像 ENV）                 | Tomcat / 容器入口 | ROOT.xml 生成位置；compose / pod.yaml 显式设置以与 Dockerfile 保持一致 |
| `WAIT_FOR_DB`  | `1`（compose / pod.yaml），未设置时为不等待   | 容器入口      | 设为 `1` 时启动 Tomcat 前先用 `nc` 等待 DB 端口；独立 `docker run` / `podman run` 需自行设置 |

`docker compose` 把数据库端口映射为宿主机 `3307`（`3307:3306`），本机数据库客户端可连 `localhost:3307`；容器之间仍通过服务名 `db:3306` 通信。Compose CLI 会读取 `.env` 用于 `${VAR}` 插值：`docker-compose.yml` 的数据库/应用密码均为 `${VAR:?…}` 引用，因此请先 `cp .env.example .env`；`.env.example` 自带可用的开发默认值。

## 测试 / Testing

Maven 测试套件（`mvn test`）共 **26 个测试类**（24 个单元测试 + 2 个集成测试）：

- **单元测试**（无需容器，始终运行）：`PasswordPolicyTest`、`CsrfTest`、`ClientIpTest`、`LoginServletTest`、`RegisterServletTest`、`ResetPasswordRequestServletTest`、`ResetPasswordServletTest`、`UserDAOUnitTest`、`LoanDAOUnitTest`、`HoldDAOUnitTest`、`EventDAOUnitTest`、`CatalogDAOPaginationTest`、`HomeServletEscapeTest`、`HomeServletLoanRenderTest`、`LoanServletTest`、`IsbnTest`、`RateLimitFilterTest`、`HealthServletTest`、`SecurityHeadersFilterTest`、`SessionAgeFilterTest`、`NotificationDAOTest`、`HistoryServletTest`、`ProfileServletTest`、`HomeServletBadgeTest`。Servlet 级流程测试覆盖 `LoginServletTest`、`RegisterServletTest`、`ResetPassword*Test`、`LoanServletTest`；**不存在** `AuthFlowServletIT` 这样的 TODO。
- **集成测试**（Testcontainers，需要 Docker）：`UserDAOIT`、`LoanDAOIT` 在 Testcontainers 拉起的真实 `mariadb:11` 上验证 DAO —— 插入/查询、重复用户名拒绝、N 次失败后锁定、计数重置，以及借书/还书/续借循环。这两个类**依赖容器**：没有 Docker 守护进程时通过 JUnit assumption 跳过（不会判为失败）。CI 有 Docker 会运行；本机可能没有。
- **Surefire 配置**：`pom.xml` 的 Surefire 把 `**/*IT.java` 纳入测试（`pom.xml:142–147`）。

使用便携工具链运行：

```sh
mvn clean test -DfailIfNoTests=false
```

（`-o` 离线模式只有在本地 `~/.m2` 缓存完整时才可用；CI 使用非离线构建。）

基于容器的测试需要 Docker（Testcontainers 拉取 `mariadb:11`）；纯单元测试不需要。

## CI

`.github/workflows/build.yml`（名称 “Build, Test and Scan Docker Images”）在 push 到 `main`、pull request、手动 `workflow_dispatch` 以及每日定时任务（`0 2 * * *`）时运行：

- **测试**：`mvn -B -ntp -DfailIfNoTests=false test`，打印并上传 `target/surefire-reports`（`surefire-reports` artifact）。
- **镜像构建**：构建应用镜像（`Dockerfile`）与数据库镜像（`Dockerfile.db`）。
- **安全扫描与 SBOM**：Trivy 对应用镜像做 CRITICAL/HIGH（仅可修复项）门禁，报告打印并上传（`trivy-app-report`），同时生成 CycloneDX SBOM 并上传（`group-work-app-sbom`）。
- **发布**：非 PR 事件推送到 GHCR 的 `ghcr.io/<owner>/group-work` 与 `ghcr.io/<owner>/group-work-db`，标签为 `:latest` 与 `:cache-<short-sha>`（本仓库为 `ghcr.io/abitorae/...`）。

## 功能路线图 / Roadmap

> 状态截至 2026-12：条目 1–20 已全部实现；`loans` 不再只读，读者可以借书、还书、续借、预约缺货图书，并查看阅读历史、个人资料与站内通知。

**已完成（2026-12）**

| # | 功能 | 交付内容 |
|---|------|----------|
| 1 | 借书流程 | `LoanDAO.checkout()`（`LoanDAO.java:98`）、`/loan` 的 `checkout` 动作、递减 `books.available_count`、主页借阅行 |
| 2 | 还书流程 | `LoanDAO.returnBook()`（`:136`）、`/loan` 的 `return` 动作、恢复 `available_count` |
| 3 | 续借 | `LoanDAO.renew()`（`:174`）、`loans.renewed` 列（`db/schema.sql:147`）、未逾期且仅一次守卫 |
| 4 | 逾期处理 | `LoanRecord.isOverdue()`（`LoanDAO.java:56`）、主页逾期状态、逾期借阅禁止续借 |
| 5 | 按用户名申请密码重置（尚未接入邮件发送） | `ResetPasswordRequestServlet`（`/reset`）、`ResetPasswordServlet`（`/reset/confirm`）、`password_reset_tokens` 表（`db/schema.sql:156`）、`MailConfig`、注册页邮箱字段（`web/register.html:90`） |
| 6 | 缺货图书预约/预留 | `HoldDAO.placeHold()`（`:65`）/`releaseHold()`（`:98`）、`holds` 表（`db/schema.sql:193`）、`/loan` 的 `hold` / `release_hold` 动作 |
| 7 | 图书详情页 | `BookServlet`（`/book`）、`web/book.html`、`CatalogDAO.findById()`（`:154`）/`findRelated()`（`:191`）；仅 `cover_url` 列仍未加入 |
| 8 | 搜索分页与主题分面 | `CatalogDAO.search(term, genre, author, availableOnly, page, perPage)`（`:93`）、`DEFAULT_PER_PAGE=20`、`facets()`（`:149`）、`CatalogDAOPaginationTest` |
| 9 | ISBN 精确查询 | `IsbnServlet`（`/isbn`）、`CatalogDAO.findByIsbn()`（`:170`）、`IsbnTest` |
| 10 | 活动报名（含容量） | `EventServlet`（`/event`）、`EventDAO.rsvp()`（`:92`）/`cancelRsvp()`（`:123`）、`event_rsvps` 表（`db/schema.sql:215`）、`capacity` / `registered_count` 列（`:212–213`） |
| 11 | 站内通知 | `notifications` 表（`db/schema.sql` 末尾，含去重唯一键）、`NotificationDAO`、`/notifications` + `web/notifications.html`、主页角标 `<!--NOTIFICATION_BADGE-->`、逾期/预约可取/报名确认生产者（`HomeServlet`、`LoanDAO.returnBook`、`EventDAO.rsvp`）、`NotificationDAOTest` |
| 12 | 管理员/馆员控制台 + 操作审计 | `AdminServlet`（`/admin`，books/events/loans/audit 四个分区）、`StaffFilter`（`/admin`、`/admin/*` 角色门禁，403 → `/error.html`）、`web/admin.html`、`CatalogDAO.insertBook()`、`EventDAO.createEvent()`、`LoanDAO.returnByLoanId()`/`findActive()`、`audit_log` 表（`db/schema.sql` 末尾）、`AuditDAO`、`AdminServletTest`/`StaffFilterTest`/`AuditDAOUnitTest` |
| 17 | 馆员 TOTP 双因素认证 | `Totp`（RFC 6238，HMAC-SHA1/6 位/30 秒，内联 Base32）、`LoginServlet` 的 pending 2FA 分支、`TotpVerifyServlet`（`/login/totp`，±1 步窗口 + `totp_last_used_step` 防重放）、`TotpEnrollServlet`（`/admin/totp`）、`web/totp.html`/`web/admin_totp.html`、`users.totp_*` 列、`TotpTest`/`TotpVerifyServletTest` |
| 13 | 健康/就绪端点 | `HealthServlet`（`/healthz`、`/readyz`，`HealthServlet.java:46`）、`pod.yaml:121` 的 `livenessProbe`、`docker-compose.yml:68` 的 app healthcheck、`HealthServletTest` |
| 14 | Content-Security-Policy 响应头 | `SecurityHeadersFilter` 发送严格 CSP（`SecurityHeadersFilter.java:44`）、内联脚本迁至 `web/assets/{enter,login,register,reset,reset_confirm}.js`、`SecurityHeadersFilterTest` |
| 15 | 会话加固 | `web/WEB-INF/web.xml:46` 的 `<session-config>`（30 分钟、COOKIE、HttpOnly）、`SessionAgeFilter`（8 小时绝对上限，`SESSION_MAX_AGE_MINUTES`）、`login_at`（`LoginServlet.java:94`）、`msg_auth_expired`、`SessionAgeFilterTest` |
| 18 | 阅读历史 | `LoanDAO.findReturnedByUserId()`（按 `returned_at DESC` + `COUNT(*)` 分页）、`HistoryServlet`（`/history`）、`web/history.html`、`HistoryServletTest` |
| 19 | 个人资料页 | `UserDAO.findProfile()` / `updateDisplayName()` / `updateEmail()`、`ProfileServlet`（`/profile`）、`web/profile.html`、主页问候优先 `display_name` 并回退用户名、`ProfileServletTest` |
| 20 | 指标端点与结构化日志投递 | `MetricsFilter`（`@WebFilter("/*")`：servletPath 归并的路由桶 + 状态类 + 10–5000 ms 直方图，排除 `/metrics`、`/healthz`、`/readyz`）、`MetricsServlet`（`/metrics`，Prometheus text 0.0.4，反射读取 DBCP2 `getNumActive/getNumIdle/getNumWaiters/getMaxTotal`，非 DBCP 池输出 `NaN`，可选 `METRICS_TOKEN`）、`Dao.pooledDataSource()`、`logback-file.xml`（可选 10 MB × 5 文件 appender，默认仅 stdout）、`MetricsFilterTest`/`MetricsServletTest`、`docs/api.md` 与 `podman.md` 日志投递/监控章节 |
| 16 | 课堂时间突发流量负载测试 | `loadtest/k6.js`（0→100→500 VU、hold 5 min；登录后随机检索，并混入 3% 借书 / 2% 报名，CSRF 从页面解析）、`docker-compose.loadtest.yml`（grafana/k6 overlay）、`loadtest/README.md` 运行手册 + `RESULTS_TEMPLATE.md`；阈值 p95 < 500 ms、错误率 < 1%、无挂起 5xx；`HomeServlet` 活动缓存 90 s 已在报告中注明 |

**待实现**

暂无。剩余条目（16、20）已随本波完成。

**已否决（一行一条）**：REST/JSON API 层（ADR 0002 在此规模拒绝框架，且无外部消费者）；英文 i18n 切换（`web/assets/i18n.js` 已完成）；全文检索引擎如 Elasticsearch（此规模下索引化 LIKE + 分页已足够）；罚款/费用（本仓库无计费渠道）；外部封面图 API（经管理控制台填充 `cover_url` 列更简单）；Secure cookie 标志（为纯 HTTP 开发工具链有意关闭，见 `web/META-INF/context.xml`）。

**矛盾说明（已解决）**：早前审计称未使用的 `role` 列已被移除，但 `db/schema.sql` 仍声明它；条目 12 已把它用作控制台角色门禁（`reader`/`staff`/`admin`），并在迁移块中补齐 `email`/`display_name`/`last_login_at`。

**参考**：流通与 OPAC 行为参考 Koha 流通与 OPAC 手册；认证与会话加固参考 OWASP 认证与会话管理速查表。

## 说明 / 已知不足

- 密码使用 **BCrypt** 哈希存储（`cost=10`）；旧版本遗留的明文行会在首次成功登录时自动升级为哈希，无需手动迁移。
- 数据库连接使用 **JNDI DataSource 连接池**（Tomcat DBCP2，`maxTotal=25`，`maxIdle=5`，`maxWaitMillis=5000`，并在借出时回收泄漏连接），不再是每次请求新建 `DriverManager` 连接。连接参数在 `web/META-INF/context.xml`；容器部署（compose / podman）由 `entrypoint.sh` 在 `DB_JNDI_RESOURCE=1` 时自动生成 `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml` 覆盖，裸 Tomcat 部署才需手动创建。
- `web/WEB-INF/web.xml` 声明错误页、`SecurityHeadersFilter` / `RateLimitFilter`，以及 `<session-config>`（30 分钟空闲超时、COOKIE 跟踪、HttpOnly；`secure=false` 由 TLS 终结处翻转）；其余 Servlet/Filter（含绝对会话上限 `SessionAgeFilter`）通过 `@WebServlet` / `@WebFilter` 注册。`SecurityHeadersFilter` 现在发送严格 CSP，所有内联脚本已迁至 `web/assets/*.js`。
- `home.html` 是受 `AuthFilter` 保护的读者主页，由 `HomeServlet` 服务端渲染：从会话读取用户名（不再通过 URL 参数传递），提供馆藏检索（`?q=`）、主题/著者分面、仅可借筛选、分页（`page` / `per_page`，默认每页 20 条）、我的借阅（借书/还书/续借）、预约/释放预约、近期活动与报名/取消报名，以及图书详情链接；未登录访问会被重定向到 `/index.html?auth=required`。
- `history.html`、`profile.html`、`notifications.html` 同样由 `AuthFilter` 保护并服务端渲染：`/history` 分页展示已归还借阅；`/profile` 仅允许更新当前会话读者的显示名称（≤128）与邮箱（≤255，复用注册的邮箱语法校验），POST 校验 CSRF；`/notifications` 展示未读与最近通知，`action=read|read_all` 标记已读。三个页面只加载外部脚本，兼容 Wave A 的 CSP。
- 运维可见性：`/metrics` 输出 Prometheus 文本（请求计数/延迟直方图、DBCP2 连接池与 JVM 指标），`/healthz` 与 `/readyz` 分别用于存活/就绪；`MetricsFilter` 排除这三个路径以免抓取噪声。日志仍是 stdout 单行 JSON，由容器运行时与宿主机采集器（Vector/Fluent Bit/Promtail/CloudWatch）投递；可选 `logback-file.xml` 追加 10 MB × 5 的本地滚动文件。`loadtest/` 提供针对 `maxTotal=25` 连接池的 k6 课堂突发压测脚本与运行手册。
- `target/` 不应提交或被直接对外提供（见上文说明）。
