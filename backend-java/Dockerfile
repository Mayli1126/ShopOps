# T01 minimal Java 21 placeholder image; T02 replaces with the Spring Boot build.
FROM eclipse-temurin:21-jdk-alpine

WORKDIR /app
COPY src/Main.java /app/src/Main.java
RUN javac -d /app/classes /app/src/Main.java

ENV PORT=8080 \
    SHOPOPS_ENV=dev
EXPOSE 8080

HEALTHCHECK --interval=10s --timeout=3s --start-period=10s --retries=5 \
  CMD wget -q -O - http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"' || exit 1

CMD ["java", "--add-modules", "jdk.httpserver", "-cp", "/app/classes", "Main"]
