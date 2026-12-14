FROM eclipse-temurin:25-jdk AS builder

WORKDIR /workspace

COPY . .

RUN chmod +x gradlew

RUN ./gradlew bootJar --no-daemon \
    && cp build/libs/*.jar /workspace/bank.jar


FROM eclipse-temurin:25-jre

WORKDIR /app

RUN groupadd --system bank \
    && useradd --system --gid bank bank

COPY --from=builder \
    --chown=bank:bank \
    /workspace/bank.jar \
    /app/bank.jar

USER bank

EXPOSE 8090

ENTRYPOINT ["java", "-jar", "/app/bank.jar"]
