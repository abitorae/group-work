# group-work

> 本 README 默认中文；English version available in [README.en.md](README.en.md).

一个基于 Java 的登录/注册 Servlet（Jakarta Servlet 6.0，Tomcat 10），后端使用 MariaDB，
可通过 **docker-compose** 或 **podman kube play** 容器化部署。

## 功能特性

- 登录表单（`web/index.html`）+ 登录 Servlet（`/login`），校验 MariaDB 中的用户
- 注册表单（`web/register.html`）+ 注册 Servlet（`/register`），服务端执行密码策略校验（≥8 字符、含大写/小写/数字、UTF-8 ≤72 字节）并以 BCrypt 哈希存储
- 登录成功后跳转的欢迎页（`web/home.html`）
- 统一错误页（`web/error.html`，由 `web.xml` 映射 404 / 500 / 未捕获异常）
- Maven WAR 构建（`ROOT.war`，部署为 Tomcat 10 的 `/`）
- 两个镜像：应用（`Dockerfile`，Tomcat + headless JRE）与数据库（`Dockerfile.db`，MariaDB 11 + 初始化 schema）
- 两条等效的部署路径：`docker-compose.yml` 与 `pod.yaml`
- CI：GitHub Actions 构建应用镜像并推送到 GHCR

## 仓库结构

```
group-work/
├── src/groupwork/auth/    # Servlet（LoginServlet、RegisterServlet）
├── src/groupwork/db/      # 数据库辅助类（Dao）
├── web/                   # index.html、register.html、home.html、error.html、WEB-INF/web.xml
├── db/schema.sql          # 幂等 schema + 种子用户 admin（密码以 BCrypt 哈希存储）
├── Dockerfile             # 应用镜像：Maven 构建 → Tomcat 10 + headless JRE 21
├── Dockerfile.db          # 数据库镜像：mariadb:11 + db/schema.sql
├── docker-compose.yml     # db + app，健康检查，DB_URL=jdbc:mariadb://db:3306/groupwork
├── pod.yaml               # podman 原生等效配置（Pod 规范，probe 探活数据库）
├── entrypoint.sh          # 执行 catalina.sh run
├── .env.example           # 环境变量模板（compose 不会自动读取）
├── .dockerignore          # 构建上下文排除项
├── pom.xml                # Maven（war，Java 21，jakarta.servlet-api，mariadb-java-client，jbcrypt）
├── podman.md              # Podman 使用说明
└── .github/workflows/build.yml   # 构建并推送到 GHCR（push 到 main + 每日定时）
```

## 前置要求

- **本地构建：** Java 21（JDK）与 Maven 3.9+
- **容器化运行：** Docker（含 `docker compose`）**或** Podman（含 `podman kube play`）

## 本地构建（非容器）

```sh
mvn clean package  # -> target/ROOT.war
```

应用在**运行**时通过环境变量连接**外部** MariaDB（`mvn package` 本身不需要它们，以下为默认值）：

```sh
export DB_URL="jdbc:mariadb://127.0.0.1:3306/groupwork"
export DB_USER="groupwork"
export DB_PASSWORD="groupwork_pw"
```

应用需要一个包含 `users` 表的 `groupwork` 数据库，可用 `db/schema.sql` 初始化：

```sh
mariadb -u root -p < db/schema.sql
```

然后将 `target/ROOT.war` 部署到本地 Tomcat 10，并打开 <http://localhost:8080/>。

## 使用 Docker 运行（compose）

```sh
docker compose up -d --build
curl -i -X POST -d "username=admin&password=123456" http://localhost:8080/login
# 预期：302 Location: /home.html?user=admin
```

清理：

```sh
docker compose down        # 加 -v 可同时删除 db-data 数据卷
```

**凭据**来自 `docker-compose.yml`（及 `Dockerfile.db`）：数据库/用户 `groupwork`，密码 `groupwork_pw`，种子登录账号 `admin` / `123456`（库内以 BCrypt 哈希存储）。可通过下方「配置」一节的环境变量覆盖。

## 使用 Podman 运行（kube play）

`pod.yaml` 将 `docker-compose.yml` 镜像为单个 Pod。Pod 没有 `depends_on`，也不能用 init 容器等待同 Pod 内的 db（会死锁），因此数据库就绪改由 db 容器的 `startupProbe` / `readinessProbe` 探活。

```sh
podman build -f Dockerfile    -t groupwork-app:latest .
podman build -f Dockerfile.db -t groupwork-db:latest .
podman kube play pod.yaml
```

清理：

```sh
podman kube down pod.yaml
```

数据库在 **Pod 内部**通过 `127.0.0.1:3306` 访问（容器共享 Pod 网络命名空间），因此 `pod.yaml` 设置 `DB_URL=jdbc:mariadb://127.0.0.1:3306/groupwork`，与 compose 的服务名 `db` 不同。Podman 的 `db-data` 卷是 `emptyDir`——除非改为持久卷声明（persistent volume claim），否则数据是临时的。详见 `podman.md`。

## 配置

| 变量           | 默认值                                        | 使用方      | 说明                              |
|----------------|-----------------------------------------------|-------------|-----------------------------------|
| `DB_URL`       | `jdbc:mariadb://127.0.0.1:3306/groupwork`     | 应用        | compose 改用 `db:3306`            |
| `DB_NAME`      | `groupwork`                                   | 数据库镜像  | MariaDB 数据库名                  |
| `DB_USER`      | `groupwork`                                   | 应用 / 数据库 | MariaDB 应用用户                |
| `DB_PASSWORD`  | `groupwork_pw`                                | 应用 / 数据库 | MariaDB 应用用户密码            |

`docker compose` 把数据库端口映射为宿主机 `3307`（`3307:3306`），本机数据库客户端可连 `localhost:3307`；容器之间仍通过服务名 `db:3306` 通信。仓库中的 `.env.example` 仅是变量模板，compose 不会自动读取 `.env`。

## CI

`.github/workflows/build.yml` 在每次 push 到 `main` 以及每日定时任务（`0 2 * * *`）时构建应用镜像并推送到 GHCR：

```
ghcr.io/abitorae/group-work:latest
```

## 说明 / 已知不足

- 密码使用 **BCrypt** 哈希存储（`cost=10`）；旧版本遗留的明文行会在首次成功登录时自动升级为哈希，无需手动迁移。
- 无连接池；每次登录都会新建一个 `DriverManager` 连接。
- `web/WEB-INF/web.xml` 仅声明错误页（Servlet 通过 `@WebServlet` 注册）。
- `home.html` 是占位欢迎页；登录后未强制会话/授权。
