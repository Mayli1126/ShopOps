# T02 Java 21 Spring Boot skeleton image.
FROM eclipse-temurin:21-jdk-alpine AS build

ARG MAVEN_MIRROR_URL=https://maven.aliyun.com/repository/public

WORKDIR /workspace
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw \
    && mkdir -p /root/.m2 \
    && printf '%s\n' \
       '<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">' \
       '<mirrors><mirror><id>build-mirror</id><mirrorOf>central</mirrorOf>' \
       "<url>${MAVEN_MIRROR_URL}</url>" \
       '</mirror></mirrors></settings>' > /root/.m2/settings.xml
COPY src src
RUN MVNW_REPOURL="${MAVEN_MIRROR_URL}" ./mvnw -q -DskipTests package

FROM eclipse-temurin:21-jdk-alpine

WORKDIR /app
ENV PORT=8080 \
    SHOPOPS_ENV=dev
COPY --from=build /workspace/target/shopops-backend.jar /app/app.jar

EXPOSE 8080

HEALTHCHECK --interval=10s --timeout=3s --start-period=20s --retries=8 \
  CMD wget -q -O - http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"' || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
