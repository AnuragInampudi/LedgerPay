# One Dockerfile for all eight services. The jar must already be built on the host:
#
#   ./mvnw -B -DskipTests package
#   docker build --build-arg MODULE=config-server -t ledgerpay/config-server:local .
#
# (scripts/build-images does both.) Docker Compose passes MODULE for each service.
#
# Decision (spec 11 "pick one, document"): a Dockerfile with Spring Boot LAYERED JARS instead of
# "mvnw spring-boot:build-image". Reasons: every line here can be explained, it needs no large
# buildpack builder image, and the layering below makes rebuilds fast.

# ---- stage 1: split the fat jar into layers -------------------------------------------------
FROM eclipse-temurin:21-jre AS extract
ARG MODULE
WORKDIR /work
# *.jar does not match the "*.jar.original" file that Spring Boot leaves next to the fat jar.
COPY ${MODULE}/target/${MODULE}-*.jar app.jar
# Spring Boot's "tools" jar mode unpacks the jar into four folders, ordered from
# "changes almost never" (third-party libraries) to "changes on every build" (our classes).
RUN java -Djarmode=tools -jar app.jar extract --layers --destination extracted

# ---- stage 2: the runtime image -------------------------------------------------------------
FROM eclipse-temurin:21-jre
# Do not run as root: if the application is compromised, the attacker is an unprivileged user.
RUN useradd --system --uid 10001 --no-create-home ledgerpay
WORKDIR /app
# One COPY = one image layer. Docker reuses a layer when its content did not change, so after a
# code change only the small last layer is rebuilt and pushed - not 80 MB of libraries.
COPY --from=extract /work/extracted/dependencies/ ./
COPY --from=extract /work/extracted/spring-boot-loader/ ./
COPY --from=extract /work/extracted/snapshot-dependencies/ ./
COPY --from=extract /work/extracted/application/ ./
USER ledgerpay
# Exec form (JSON array): java is PID 1 and receives SIGTERM directly, so "docker stop" lets
# Spring shut down gracefully instead of being killed after the timeout.
ENTRYPOINT ["java", "-jar", "app.jar"]
