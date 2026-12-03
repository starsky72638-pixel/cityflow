# 行程服务。运行层镜像，jar 由宿主机 mvn package 产出。
# 完整的取舍说明见 cityflow-driver/Dockerfile。

FROM docker.1ms.run/library/eclipse-temurin:23-jre

ENV TZ=Asia/Shanghai
RUN ln -snf /usr/share/zoneinfo/$TZ /etc/localtime && echo $TZ > /etc/timezone

WORKDIR /app

COPY --chown=1000:1000 target/*.jar app.jar

USER 1000:1000

EXPOSE 8085

ENTRYPOINT ["java", \
  "-XX:MaxRAMPercentage=60", \
  "-XX:+UseG1GC", \
  "-XX:+HeapDumpOnOutOfMemoryError", \
  "-XX:HeapDumpPath=/tmp", \
  "-Xlog:gc*:stdout:time", \
  "-jar", "app.jar"]
