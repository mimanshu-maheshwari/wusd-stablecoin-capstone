ARG RUNTIME_IMAGE=eclipse-temurin:25-jre

FROM eclipse-temurin:25-jdk AS builder

WORKDIR /workspace

COPY gradlew settings.gradle build.gradle ./
COPY gradle ./gradle
COPY src ./src

RUN chmod +x gradlew \
  && ./gradlew --no-daemon bootJar \
  && cp build/libs/*-SNAPSHOT.jar /workspace/application.jar

FROM ${RUNTIME_IMAGE}

WORKDIR /app

RUN groupadd --gid 10001 application \
  && useradd --uid 10001 --gid 10001 --no-create-home --shell /usr/sbin/nologin application

COPY --from=builder --chown=10001:10001 /workspace/application.jar /app/application.jar

USER 10001:10001

ENTRYPOINT ["java", "-jar", "/app/application.jar"]
