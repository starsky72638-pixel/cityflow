# 运行层镜像：只放 JRE + jar，不含 JDK、Maven、源码。
# 前提是先在宿主机执行 mvn package，target/*.jar 已存在。
#
# 为什么不用多阶段构建：本项目 JDK 23 不是 LTS，找「Maven + JDK23」的基础镜像
# 比预构建 jar 麻烦得多；而且预构建的构建缓存命中率高得多。

# 基础镜像走可用的镜像源。
# 写成 docker.io/library/... 的话，BuildKit 每次构建都要去 Docker Hub 验证 manifest，
# 本机网络到不了 registry-1.docker.io，构建会在 FROM 这一步就失败（哪怕本地已有镜像）。
# 以后有了私有仓库或内网 Registry，把这里换成对应地址即可。
FROM docker.1ms.run/library/eclipse-temurin:23-jre

# 时区必须在镜像里设。只写 ENV TZ 不够——基础镜像没装 tzdata 的话，
# /etc/localtime 仍是 UTC，日志会差 8 小时。
ENV TZ=Asia/Shanghai
RUN ln -snf /usr/share/zoneinfo/$TZ /etc/localtime && echo $TZ > /etc/timezone

WORKDIR /app

# Maven 打出来的可执行包已包含全部依赖，只需要这一个文件
COPY --chown=1000:1000 target/*.jar app.jar

# 非 root 运行。这里直接用数字 UID，镜像里不需要存在对应的 passwd 记录，
# 内核只按 UID 判权限。容器逃逸时这是最后一道防线。
USER 1000:1000

EXPOSE 8082

# 不写死 -Xmx：MaxRAMPercentage 让 JVM 按容器的 limits.memory 算堆，
# 以后改 limit 不用动 Dockerfile。limit 1Gi 时堆约 600MB。
# GC 日志打到 stdout，容器日志直接能看，不落文件。
ENTRYPOINT ["java", \
  "-XX:MaxRAMPercentage=60", \
  "-XX:+UseG1GC", \
  "-XX:+HeapDumpOnOutOfMemoryError", \
  "-XX:HeapDumpPath=/tmp", \
  "-Xlog:gc*:stdout:time", \
  "-jar", "app.jar"]
