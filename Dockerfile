# L3: multi-stage build so the runtime image never carries the JDK's compiler/build tools or the .m2 cache.
# Build stage: the project's own Maven Wrapper, not a bare `maven` image - the wrapper pins the exact Maven
# version this project builds with everywhere else (IDE, CI-to-be, developer machines), so the container build
# uses the identical toolchain rather than whatever a generic maven:* tag happens to ship.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /build
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
# The build must not depend on mvnw's file mode in the checkout: from a Windows commit it can be 100644, and a Linux
# clone then has a non-executable mvnw ("./mvnw: Permission denied", exit 126 - docs/bugs/mvnw-not-executable.md).
# git also records it as 100755 now; this line keeps the image build correct even if that mode regresses.
RUN chmod +x mvnw
# Dependencies first, cached separately from source changes - the common Docker-layer-caching trick, so an
# edit to a .java file does not re-download the whole dependency tree on every image rebuild.
RUN ./mvnw -q -B dependency:go-offline
COPY src/ src/
RUN ./mvnw -q -B package -DskipTests

# Runtime stage: JRE only, non-root user (a container running as root is a needless privilege for a plain
# Spring Boot jar with no reason to touch anything outside its own process). curl is added only so
# docker-compose.yml's healthcheck has something to call - not otherwise needed by the app.
FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
# D-04: a FIXED uid/gid, not whatever `useradd --system` picks. On the deployment VM the Fabric MSP keys and the
# A2 wallet are host files mounted read-only into this container; they are written 0600 by the host user, so the
# operator grants this exact gid read access (`chgrp -R 10001 <dir> && chmod -R g+rX <dir>`, keys 0640). An
# unpredictable uid would make that step impossible to write down. Override with --build-arg if 10001 clashes.
ARG APP_UID=10001
ARG APP_GID=10001
RUN groupadd --system --gid "${APP_GID}" blockevidence \
    && useradd --system --uid "${APP_UID}" --gid "${APP_GID}" --create-home --shell /usr/sbin/nologin blockevidence
WORKDIR /app
COPY --from=build /build/target/backend-*.jar app.jar
RUN chown blockevidence:blockevidence app.jar
USER blockevidence
EXPOSE 8080
# N-01: heap as a share of the CONTAINER's memory limit, not the host's. docker-compose.prod.yml caps the backend
# at 1536m, so 75% gives a ~1.1 GB max heap and leaves the rest of an 8 GB VM to Fabric (peers, orderer, CAs,
# chaincode containers), Postgres and IPFS. ExitOnOutOfMemoryError: a JVM that has hit OOM is in an unknown state;
# exiting lets the restart policy bring up a clean one instead of serving half-broken requests.
# JDK_JAVA_OPTIONS (read by the `java` launcher only), so it can still be overridden per environment.
ENV JDK_JAVA_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
# N-01: the image carries its own healthcheck, so it is healthy-checked even when run without Compose. Same
# probe as docker-compose.yml's (which overrides this one there). /actuator/health is public, status only.
HEALTHCHECK --interval=10s --timeout=5s --start-period=60s --retries=10 \
    CMD curl -sf http://localhost:8080/actuator/health | grep -q '"status":"UP"' || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
