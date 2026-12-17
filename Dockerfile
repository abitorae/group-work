# ---------- Stage 1: 用 Maven 编译打包 ----------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build

# Maven Central 会按出口 IP 限流（HTTP 429），GitHub Actions 的共享 runner
# 很容易中招且会持续几分钟。传了 MAVEN_MIRROR_URL 才写 settings.xml 改走镜像，
# 不传则保持官方 Central，本地构建行为不变。
ARG MAVEN_MIRROR_URL=""
RUN if [ -n "$MAVEN_MIRROR_URL" ]; then \
        mkdir -p /root/.m2 && \
        printf '%s\n' \
            '<settings>' \
            '  <mirrors>' \
            '    <mirror>' \
            '      <id>central-mirror</id>' \
            "      <url>${MAVEN_MIRROR_URL}</url>" \
            '      <mirrorOf>central</mirrorOf>' \
            '    </mirror>' \
            '  </mirrors>' \
            '</settings>' > /root/.m2/settings.xml; \
    fi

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
# netcat-openbsd provides `nc` so entrypoint.sh's WAIT_FOR_DB probe actually
# runs (the image's default shell is dash, which has no /dev/tcp).
# `apt-get upgrade` pulls the latest security fixes for every installed package
# at build time, so fixable OS-package CVEs in the debian:trixie-slim base do
# not trip the Trivy CRITICAL/HIGH gate (ignore-unfixed already skips CVEs with
# no available fix).
RUN apt-get update && apt-get install -y --no-install-recommends \
    openjdk-21-jre-headless \
    tomcat10 \
    netcat-openbsd \
    && apt-get upgrade -y \
    && rm -rf /var/lib/apt/lists/*

# Runtime dirs for Tomcat temp. conf/Catalina/localhost is where entrypoint.sh
# writes the generated ROOT.xml JNDI override (DB_JNDI_RESOURCE=1); it must be
# writable by the non-root `tomcat` user (chown'd below).
RUN mkdir -p /usr/share/tomcat10/temp /etc/tomcat10/conf/Catalina/localhost \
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

# Run as the non-root `tomcat` user created by the tomcat10 package. Tomcat
# needs write access to its runtime dirs (logs/temp/work/webapps) and to the
# unpacked ROOT app; chown them here (after the COPY above) so the app does not
# run as root. /usr/share/tomcat10 (catalina.sh) stays world-readable.
RUN mkdir -p \
        /etc/tomcat10/logs \
        /etc/tomcat10/temp \
        /etc/tomcat10/work \
        /etc/tomcat10/webapps \
        /etc/tomcat10/conf/Catalina/localhost \
        /usr/share/tomcat10/temp \
    && chown -R tomcat:tomcat \
        /etc/tomcat10/logs \
        /etc/tomcat10/temp \
        /etc/tomcat10/work \
        /etc/tomcat10/webapps \
        /etc/tomcat10/conf/Catalina/localhost \
        /usr/share/tomcat10/temp

USER tomcat

EXPOSE 8080

ENTRYPOINT ["/entrypoint.sh"]
