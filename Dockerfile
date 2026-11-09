# api-gateway-auth Dockerfile —— 多阶段构建
#
# Stage 1: Maven 构建
FROM maven:3.9-eclipse-temurin-17 AS builder

WORKDIR /build

# 先复制 pom.xml 依赖，让 Docker 层缓存生效（依赖没变就不会重新下载）
COPY pom.xml ./
RUN mvn dependency:go-offline -B -q || true

# 再复制源码 + 构建
COPY src ./src
RUN mvn clean package -DskipTests -B -q

# Stage 2: 运行时（JRE-only，非 root）
FROM eclipse-temurin:17-jre

# 创建非 root 用户（安全加固）
RUN groupadd --system spring && \
    useradd --system --gid spring --home /opt/app --shell /usr/sbin/nologin spring && \
    mkdir -p /opt/app && \
    chown -R spring:spring /opt/app

WORKDIR /opt/app

# 从 builder 阶段复制最终 jar
COPY --from=builder --chown=spring:spring /build/target/api-gateway-auth.jar ./app.jar

# 切换到非 root 用户
USER spring:spring

# 环境变量默认值（可在 docker-compose 中覆盖）
ENV JAVA_OPTS="-Xms256m -Xmx512m -XX:+UseZGC" \
    SERVER_PORT="8080" \
    SPRING_PROFILES_ACTIVE="docker" \
    JWT_SECRET="CHANGE-ME-IN-PRODUCTION-TO-A-VERY-STRONG-KEY-256bits!!!" \
    SIGN_APP_SECRET="CHANGE-ME-TOO-IN-PRODUCTION-REAL-KEY-HERE-PLEASE!!!" \
    REDIS_HOST="redis" \
    REDIS_PORT="6379" \
    MYSQL_HOST="mysql" \
    MYSQL_PORT="3306" \
    MYSQL_USERNAME="root" \
    MYSQL_PASSWORD="root"

# 健康检查（依赖 Actuator）
HEALTHCHECK --interval=30s --timeout=3s --start-period=60s --retries=3 \
  CMD wget --no-verbose --tries=1 --spider http://localhost:8080/actuator/health || exit 1

EXPOSE 8080

ENTRYPOINT ["sh", "-c", "java ${JAVA_OPTS} -Dserver.port=${SERVER_PORT} \
    -Dspring.profiles.active=${SPRING_PROFILES_ACTIVE} \
    -Dspring.data.redis.host=${REDIS_HOST} \
    -Dspring.data.redis.port=${REDIS_PORT} \
    -Dspring.datasource.url=jdbc:mysql://${MYSQL_HOST}:${MYSQL_PORT}/gateway_auth?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai \
    -Dspring.datasource.username=${MYSQL_USERNAME} \
    -Dspring.datasource.password=${MYSQL_PASSWORD} \
    -Djwt.secret=${JWT_SECRET} \
    -Dsign.app-secret=${SIGN_APP_SECRET} \
    -jar /opt/app/app.jar"]
