# ---------- Stage 1: 用 Maven 编译打包 ----------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml ./
# 先把依赖和插件下全，这一层只由 pom.xml 决定：CI 通过 registry cache
# 能命中它，不必每次从空的 ~/.m2 重新拉，也就不会因为突发请求吃 429。
# 注意不能用 --mount=type=cache：cache mount 的内容不会随 cache-to 导出，
# 在 GitHub Actions 上等于每次都是冷启动。
# 重试是因为 Maven Central 对匿名突发请求会短暂返回 429。
RUN for i in 1 2 3; do \
        mvn -B -ntp -DskipTests dependency:go-offline && break; \
        [ "$i" = 3 ] && exit 1; \
        sleep $((i * 15)); \
    done
COPY src/ src/
COPY web/ web/
RUN for i in 1 2 3; do \
        mvn -B -ntp -DskipTests package && break; \
        [ "$i" = 3 ] && exit 1; \
        sleep $((i * 15)); \
    done

# ---------- Stage 2: 运行时镜像（仅 Tomcat + headless JRE，不含数据库） ----------
FROM debian:trixie-slim

ENV DEBIAN_FRONTEND=noninteractive
ENV CATALINA_HOME=/usr/share/tomcat10
ENV CATALINA_BASE=/etc/tomcat10

# Install Java (headless JRE) and Tomcat. MariaDB is NOT installed here:
# the app connects to an external database via DB_URL.
RUN apt-get update && apt-get install -y --no-install-recommends \
    openjdk-21-jre-headless \
    tomcat10 \
    && rm -rf /var/lib/apt/lists/*

# Runtime dirs for Tomcat temp
RUN mkdir -p /usr/share/tomcat10/temp /etc/tomcat10/conf \
    && ln -sf ../server.xml /etc/tomcat10/conf/server.xml \
    && ln -sf ../web.xml /etc/tomcat10/conf/web.xml \
    && ln -sf ../context.xml /etc/tomcat10/conf/context.xml \
    && ln -sf ../tomcat-users.xml /etc/tomcat10/conf/tomcat-users.xml

# Application database connection defaults (overridable at runtime)
ENV DB_URL=jdbc:mariadb://127.0.0.1:3306/groupwork
ENV DB_NAME=groupwork
ENV DB_USER=groupwork
ENV DB_PASSWORD=groupwork_pw

COPY entrypoint.sh /entrypoint.sh
RUN sed -i 's/\r$//' /entrypoint.sh && chmod +x /entrypoint.sh

# 部署 Maven 打出的 ROOT 应用（含 Servlet class 与依赖 jar）
RUN rm -rf /etc/tomcat10/webapps/ROOT
COPY --from=build /build/target/ROOT /etc/tomcat10/webapps/ROOT

EXPOSE 8080

ENTRYPOINT ["/entrypoint.sh"]
