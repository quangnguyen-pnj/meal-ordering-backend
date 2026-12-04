# syntax=docker/dockerfile:1
# Java API image (Spring Boot). Build context is this repository's root:
#   docker build -t meal-api .                 runtime image
#   docker build --target test .               CI checks: Spotless, compile, all tests (ci/test.sh)
# Flyway applies the database migrations when the API starts.
FROM eclipse-temurin:25-jdk-noble AS source
# One Maven home (wrapper and repository) shared by every stage through a build cache.
ENV MAVEN_USER_HOME=/m2 \
    MAVEN_OPTS=-Dmaven.repo.local=/m2/repository
# Maven runs as an unprivileged user in every stage: the embedded PostgreSQL of the tests refuses
# root, and the shared cache must not hold files only root can write.
RUN useradd --system --uid 10001 --create-home ci \
 && mkdir /build /m2 && chown ci /build /m2
USER ci
WORKDIR /build
COPY --chown=ci .mvn .mvn
COPY --chown=ci mvnw pom.xml ./
COPY --chown=ci meal-rules/pom.xml meal-rules/
COPY --chown=ci meal-api/pom.xml meal-api/
# Dependencies first, so a code change does not download them again (best effort: a miss only
# means the package step downloads them).
RUN --mount=type=cache,id=meal-m2,target=/m2,uid=10001 \
    ./mvnw -B -q dependency:go-offline -DexcludeReactor=true || true
COPY --chown=ci meal-rules/src meal-rules/src
COPY --chown=ci meal-api/src meal-api/src
COPY --chown=ci openapi.json ./

# Every check of the repository.
FROM source AS test
RUN --mount=type=cache,id=meal-m2,target=/m2,uid=10001 ./mvnw -B verify

FROM source AS build
RUN --mount=type=cache,id=meal-m2,target=/m2,uid=10001 ./mvnw -B -q -DskipTests package \
 && java -Djarmode=tools -jar meal-api/target/meal-api.jar extract --layers --launcher --destination /build/layers

FROM eclipse-temurin:25-jre-noble AS runtime
# curl is only for the container health check.
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && useradd --system --uid 10001 --home-dir /app meal
WORKDIR /app
COPY --from=build /build/layers/dependencies/ ./
COPY --from=build /build/layers/spring-boot-loader/ ./
COPY --from=build /build/layers/snapshot-dependencies/ ./
COPY --from=build /build/layers/application/ ./
USER meal
ENV TZ=Asia/Ho_Chi_Minh
EXPOSE 3001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "org.springframework.boot.loader.launch.JarLauncher"]
