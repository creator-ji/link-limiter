# ---------- Stage 1: Build ----------
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app

COPY pom.xml .
RUN mvn dependency:go-offline -B

COPY src ./src
RUN mvn clean package -DskipTests

# ---------- Stage 2: Runtime ----------
FROM eclipse-temurin:17.0.21.1_2-jre-alpine
WORKDIR /app

LABEL org.opencontainers.image.title="link-limiter" \
      org.opencontainers.image.description="Console URL shortener with click limit" \
      org.opencontainers.image.source="https://github.com/creator-ji/link-limiter"

# Обновление системных пакетов Alpine до исправленных версий в репозитории
RUN apk upgrade --no-cache

COPY --from=build /app/target/*.jar app.jar
COPY --from=build /app/target/lib ./lib

# Приложение консольное (CLI). Сетевой порт не используется:
# взаимодействие с пользователем — через stdin/stdout.
# Поэтому EXPOSE не задаётся.

ENTRYPOINT ["java", "-jar", "app.jar"]
