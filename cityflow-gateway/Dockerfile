# API 网关（WebFlux / Netty）。运行层镜像，jar 由宿主机 mvn package 产出。
# 完整的取舍说明见 cityflow-driver/Dockerfile。
#
# 注意：网关是响应式栈，内存占用比 MVC 服务低，同样的 MaxRAMPercentage
# 下堆更宽松。真要抠内存可以单独给 50%，但这属于调优阶段的事。

FROM docker.1ms.run/library/eclipse-temurin:23-jre

ENV TZ=Asia/Shanghai
RUN ln -snf /usr/share/zoneinfo/$TZ /etc/localtime && echo $TZ > /etc/timezone

WORKDIR /app

COPY --chown=1000:1000 target/*.jar app.jar

USER 1000:1000

EXPOSE 8080

ENTRYPOINT ["java", \
  "-XX:MaxRAMPercentage=60", \
  "-XX:+UseG1GC", \
  "-XX:+HeapDumpOnOutOfMemoryError", \
  "-XX:HeapDumpPath=/tmp", \
  "-Xlog:gc*:stdout:time", \
  "-jar", "app.jar"]
