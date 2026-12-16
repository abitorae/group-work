# Podman 部署（pod.yaml）

`pod.yaml` 是 `docker-compose.yml` 的 **Podman 原生等价配置**：一份 Kubernetes Pod 规范，由 `podman kube play` 消费。它在同一个 Pod 内定义两个容器（`db` = MariaDB、`app` = Tomcat WAR），镜像名、环境变量、端口与数据卷都与 compose 保持一致。

> **保持同步**：`pod.yaml` 与 `docker-compose.yml` 描述的是同一套部署。修改其一的镜像、环境变量、端口或数据卷时，请同步修改另一份。

> **数据持久化**：`pod.yaml` 的 `db-data` 卷使用 **`hostPath`**，宿主机目录默认 `/var/lib/groupwork/db-data`（**操作员可改配**，见下文“数据卷与持久化”）。Pod 停止、容器重启、`podman kube down` 拆除后，MariaDB 数据（`/var/lib/mysql`）都会保留。数据目录为空时首次启动才会执行 `db/schema.sql` 初始化。

## 1. 准备镜像

两份镜像用与 compose 相同的 Dockerfile 构建，标签也必须一致：

```sh
podman build -f Dockerfile    -t groupwork-app:latest .
podman build -f Dockerfile.db -t groupwork-db:latest .
```

- `groupwork-app:latest` —— 由 `Dockerfile` 构建：Maven 打包 `ROOT.war` 后部署到 Tomcat 10 + headless JRE 21，其 `ENTRYPOINT` 即 `entrypoint.sh`。
- `groupwork-db:latest` —— 由 `Dockerfile.db` 构建：基于 `mariadb:11`，把 `db/schema.sql` 种入 `/docker-entrypoint-initdb.d/`（首次初始化空数据目录时执行）。

## 2. 启动 Pod

```sh
podman kube play pod.yaml
```

Pod 名为 `groupwork`。Pod 没有 `depends_on`，且 `podman kube play` 仅支持 `livenessProbe`——`startupProbe` / `readinessProbe` 不受支持，会被静默丢弃（见 containers/podman 的 `kubernetes_support.md`）；因此 `pod.yaml` 不给 `db` 声明任何探针。数据库就绪改由应用侧处理：`pod.yaml` 在 `app` 容器显式设置 `WAIT_FOR_DB=1`，且应用镜像安装了 `netcat-openbsd`（提供 `nc`），因此 `entrypoint.sh` 会在启动 Tomcat 前真正轮询 DB 端口（`nc -z -w1 host port`）。`app` 容器通过镜像内置的 `/entrypoint.sh` 启动，并以 `DB_URL=jdbc:mariadb://127.0.0.1:3306/groupwork` 连接同 Pod 内的数据库。

**JNDI DataSource 覆盖（自动生成）：** `pod.yaml` 还给 `app` 容器设置 `DB_JNDI_RESOURCE=1`。`podman kube play` 不能像 compose 那样挂载任意配置文件，因此由 `entrypoint.sh` 在启动 Tomcat 之前，用 `DB_URL` / `DB_USER` / `DB_PASSWORD` 自动生成 `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml`（镜像内 `CATALINA_BASE=/etc/tomcat10`），然后 `exec catalina.sh run`。Tomcat 优先使用这个容器级 ROOT.xml 而不是 WAR 内的 `META-INF/context.xml`，所以 Pod 内的数据库主机 `127.0.0.1:3306` 会被正确写入。**无需手动创建或挂载 ROOT.xml**；生成文件权限为 `0600`。

启动后可确认生成结果：

```sh
podman exec groupwork-app cat /etc/tomcat10/conf/Catalina/localhost/ROOT.xml
```

## 3. 验证

```sh
# 应用首页
curl -i http://localhost:8080/

# 首次部署没有种子账号：先注册一个，再登录。两个 POST 都要求 CSRF token，
# 所以先 GET /csrf 并用 cookie jar 保存会话 Cookie，再带二者 POST：
BASE=http://localhost:8080
JAR=$(mktemp)
CSRF=$(curl -s -c "$JAR" "$BASE/csrf")

curl -i -b "$JAR" -c "$JAR" \
  --data-urlencode "username=alice" \
  --data-urlencode "password=Choose-A-Strong-Secret-123" \
  --data-urlencode "confirm_password=Choose-A-Strong-Secret-123" \
  --data-urlencode "csrf=$CSRF" \
  "$BASE/register"
# 预期：302 Location: /index.html?registered=1

CSRF=$(curl -s -b "$JAR" -c "$JAR" "$BASE/csrf")
curl -i -b "$JAR" -c "$JAR" -L \
  --data-urlencode "username=alice" \
  --data-urlencode "password=Choose-A-Strong-Secret-123" \
  --data-urlencode "csrf=$CSRF" \
  "$BASE/login"
# 预期：先 302 Location: /home.html，跟随重定向后 200 且页面显示 alice
# 整个冒烟测试只有 4 个请求，远低于 RateLimitFilter 每 IP 突增上限（10）。

# 查看 Pod / 容器状态
podman pod ps
podman ps --pod
```

数据库只在 **Pod 内部** 通过 `127.0.0.1:3306` 访问（容器共享 Pod 网络命名空间），因此 `pod.yaml` 设置 `DB_URL=jdbc:mariadb://127.0.0.1:3306/groupwork`，与 compose 的服务名 `db:3306` 不同。Pod 未把 3306 映射到宿主机；如需用本机客户端连库，可自行给 `db` 容器加 `hostPort` 或用 `podman port`。

> **凭据（仅开发）**：`pod.yaml` 中的 `MARIADB_PASSWORD` / `DB_PASSWORD` 等目前是明文开发默认值（`groupwork_pw` / `root_pw`）。Kubernetes Pod 规范不支持 compose 的 `${VAR}` 插值，生产环境请改为 `podman secret`（或挂载 env 文件）注入，并替换这些开发密码。应用 schema 不预置任何登录账号，首个账号请通过 `/register` 创建（或由一次性迁移写入 BCrypt 哈希）。compose 侧已通过 `.env` 插值支持覆盖。改用 secret 覆盖 `DB_USER` / `DB_PASSWORD` / `DB_URL` 后，`entrypoint.sh` 会用注入后的值重新生成 ROOT.xml，无需再手工维护该文件。

## 4. 停止与清理

```sh
podman kube down pod.yaml
# 或按 Pod 名：
podman pod stop groupwork
podman pod rm groupwork
```

### 数据卷与持久化

`db-data` 在 `pod.yaml` 中定义为 `hostPath` 卷（挂载到容器内 `/var/lib/mysql`），宿主机目录默认 `/var/lib/groupwork/db-data`，创建时若不存在会自动建目录（`type: DirectoryOrCreate`）。因此以下事件都 **不会** 丢失数据库数据：

- `podman pod stop groupwork` / 容器重启；
- `podman kube down pod.yaml`（kube play 拆除 Pod）；
- Pod 重建（`podman kube play` 再次启动）。

`/var/lib/groupwork/db-data` 是 **操作员可改配** 的：生产环境请指向一块真实磁盘或 PV 挂载点（例如 `/data/groupwork/mariadb`），并确保：

- `db` 容器内的 `mysql` 用户可写该目录（镜像的 `docker-entrypoint.sh` 会在首次初始化时调整属主；rootless podman 下请使用当前用户可写的绝对路径）；
- SELinux 启用的宿主机需重打标签：`chcon -Rt container_file_t /var/lib/groupwork/db-data`，或用 `podman kube play --security-opt label=disable`（仅在能接受该 SELinux 风险时）；
- 该目录纳入备份/快照策略（hostPath 不做任何复制或故障转移）。

**彻底重置数据库**：先 `podman kube down pod.yaml`，再删除 `/var/lib/groupwork/db-data` 目录；下次 `podman kube play` 时数据目录为空，`db/schema.sql` 会被重新种入（schema 不预置登录账号，重置后需重新通过 `/register` 创建首个账号）。只删除 Pod 或容器 **不会** 清空该目录。

## 与 docker-compose 的差异速查

| 项目        | docker-compose.yml                       | pod.yaml                                   |
|-------------|------------------------------------------|--------------------------------------------|
| DB 地址     | `db:3306`（compose 网络服务名）          | `127.0.0.1:3306`（共享 Pod 网络）           |
| 启动顺序    | `depends_on: db` + `condition: healthy`  | 不声明探针；`app` 容器设 `WAIT_FOR_DB=1`，镜像含 `netcat-openbsd`，`entrypoint.sh` 用 `nc` 等待 DB 端口 |
| DB 宿主端口 | `3307:3306`（本机工具可连 `localhost:3307`） | 不映射（仅 Pod 内 3306）                     |
| 数据卷      | 命名卷 `db-data`                          | `hostPath` `/var/lib/groupwork/db-data`（持久，操作员可改配） |
