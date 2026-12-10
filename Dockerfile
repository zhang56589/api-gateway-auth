# 直接用纯净的 JRE 运行环境
FROM eclipse-temurin:17-jre

# 创建非 root 用户（安全加固）
RUN groupadd --system spring && \
    useradd --system --gid spring --home /opt/app --shell /usr/sbin/nologin spring && \
    mkdir -p /opt/app && \
    chown -R spring:spring /opt/app

WORKDIR /opt/app

# 直接拷贝你本地已经打包好的 jar 包（名字完全匹配）
COPY target/api-gateway-auth.jar ./app.jar

# 切换用户
USER spring:spring

EXPOSE 8080

# 启动命令
ENTRYPOINT ["sh", "-c", "exec java -jar /opt/app/app.jar"]