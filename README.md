# group-work

> 本 README 默认中文；English version available in [README.en.md](README.en.md).

一个基于 Java 的登录 Servlet（Jakarta Servlet 6.0，Tomcat 10），后端使用 MariaDB，
可通过 **docker-compose** 或 **podman kube play** 容器化部署。

## 功能特性

- 登录表单（`web/index.html`）+ 登录 Servlet（`/login`），校验 MariaDB 中的用户
- 登录成功后跳转的欢迎页（`web/home.html`）
- Maven WAR 构建（`ROOT.war`，部署为 Tomcat 10 的 `/`）
- 两个镜像：应用（`Dockerfile`，Tomcat + headless JRE）与数据库（`Dockerfile.db`，MariaDB 11 + 初始化 schema）
- 两条等效的部署路径：`docker-compose.yml` 与 `pod.yaml`
- CI：GitHub Actions 构建应用镜像并推送到 GHCR

## 仓库结构

```
group-work/
├── src/groupwork/login/   # Servlet（LoginServlet）+ 数据库辅助类（DbUtil）
├── web/                   # index.html、home.html、WEB-INF/web.xml
├── db/schema.sql          # 幂等 schema + 种子用户（admin / 123456）
├── Dockerfile             # 应用镜像：Maven 构建 → Tomcat 10 + headless JRE 21
├── Dockerfile.db          # 数据库镜像：mariadb:11 + db/schema.sql
├── docker-compose.yml     # db + app，健康检查，DB_URL=jdbc:mariadb://db:3306/groupwork
├── pod.yaml               # podman 原生等效配置（Pod 规范，init 容器等待数据库就绪）
├── entrypoint.sh          # 执行 catalina.sh run
├── pom.xml                # Maven（war，Java 21，jakarta.servlet-api，mariadb-java-client）
├── podman.md              # Podman 使用说明
└── .github/workflows/build.yml   # 构建并推送到 GHCR（push 到 main + 每日定时）
```

## 前置要求

- **本地构建：** Java 21（JDK）与 Maven 3.9+
- **容器化运行：** Docker（含 `docker compose`）**或** Podman（含 `podman kube play`）

## 本地构建（非容器）

```sh
mvn package        # -> target/ROOT.war
```

应用通过环境变量连接**外部** MariaDB：

```sh
export DB_URL="jdbc:mariadb://127.0.0.1:3306/groupwork"
export DB_USER="groupwork"
export DB_PASSWORD="groupwork_pw"
mvn package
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

**凭据**来自 `docker-compose.yml`（及 `Dockerfile.db`）：数据库/用户 `groupwork`，密码 `groupwork_pw`，种子登录账号 `admin` / `123456`。可通过下方「配置」一节的环境变量覆盖。

## 使用 Podman 运行（kube play）

`pod.yaml` 将 `docker-compose.yml` 镜像为单个 Pod（含一个等待数据库就绪的 init 容器）。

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

## CI

`.github/workflows/build.yml` 在每次 push 到 `main` 以及每日定时任务（`0 2 * * *`）时构建应用镜像并推送到 GHCR：

```
ghcr.io/abitorae/group-work:latest
```

## 说明 / 已知不足

- 密码以**明文**存储（`users.password VARCHAR(255)`，种子账号 `admin/123456`）——应改为哈希存储（如 BCrypt）。
- 无连接池；每次登录都会新建一个 `DriverManager` 连接。
- `web/WEB-INF/web.xml` 为空（Servlet 通过 `@WebServlet` 注册）。
- `home.html` 是占位欢迎页；登录后未强制会话/授权。
