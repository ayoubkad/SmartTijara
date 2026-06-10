# syntax=docker/dockerfile:1.7

FROM maven:3.9.9-eclipse-temurin-21 AS builder

WORKDIR /workspace
COPY pom.xml ./
RUN --mount=type=cache,target=/root/.m2/repository \
    for attempt in 1 2 3; do \
      find /root/.m2/repository -name "*.lastUpdated" -delete; \
      mvn -B \
        -Dmaven.wagon.http.retryHandler.count=5 \
        -Dmaven.wagon.http.pool=false \
        -Dhttp.keepAlive=false \
        -Dmaven.wagon.http.readTimeout=300000 \
        -DskipTestDeps=true \
        dependency:go-offline && break; \
      if [ "$attempt" = "3" ]; then exit 1; fi; \
      find /root/.m2/repository \
        \( -path "*/org/testcontainers/*" -o -path "*/org/wiremock/*" -o -path "*/org/apache/groovy/*" \) \
        -type f \( -name "*.jar" -o -name "*.pom" -o -name "*.lastUpdated" \) -delete; \
      sleep $((attempt * 5)); \
    done
COPY src ./src
RUN --mount=type=cache,target=/root/.m2/repository \
    for attempt in 1 2 3; do \
      find /root/.m2/repository -name "*.lastUpdated" -delete; \
      mvn -B \
        -Dmaven.test.skip=true \
        -DskipTestDeps=true \
        -Dmaven.wagon.http.retryHandler.count=5 \
        -Dmaven.wagon.http.pool=false \
        -Dhttp.keepAlive=false \
        -Dmaven.wagon.http.readTimeout=300000 \
        package && break; \
      if [ "$attempt" = "3" ]; then exit 1; fi; \
      find /root/.m2/repository \
        \( -path "*/org/testcontainers/*" -o -path "*/org/wiremock/*" -o -path "*/org/apache/groovy/*" \) \
        -type f \( -name "*.jar" -o -name "*.pom" -o -name "*.lastUpdated" \) -delete; \
      sleep $((attempt * 5)); \
    done

FROM eclipse-temurin:21-jre

WORKDIR /app
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

COPY --from=builder /workspace/target/api-gateway.jar app.jar
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS} -jar app.jar"]
