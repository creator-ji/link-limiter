# ---------- Stage 1: Build ----------
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app

# Сначала копируем только pom.xml, чтобы закешировать зависимости
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Затем исходники и сборка
COPY src ./src
RUN mvn clean package -DskipTests

# ---------- Stage 2: Runtime ----------
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app

# Копируем только собранный jar и папку с зависимостями из первого этапа
COPY --from=build /app/target/*.jar app.jar
COPY --from=build /app/target/lib ./lib

# Команда запуска приложения
ENTRYPOINT ["java", "-jar", "app.jar"]
