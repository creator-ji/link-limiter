# CI/CD Pipeline — link-limiter

## 1. Обзор приложения

`link-limiter` — консольное Java-приложение (URL shortener с лимитом переходов).

- **Язык**: Java 17
- **Сборка**: Maven
- **Тесты**: JUnit 5 (unit + E2E)
- **Взаимодействие**: stdin/stdout (CLI-меню)
- **Артефакт**: `target/link-limiter-1.0-SNAPSHOT.jar`
- **Контейнеризация**: multistage Dockerfile

## 2. Логика CI/CD pipeline

Pipeline описан в `.github/workflows/ci.yml` и запускается на события `push` и `pull_request`.

### Схема jobs
push / pull_request
│
▼
┌──────────┐
│ security │ Gitleaks, Hadolint, ansible-lint, Trivy fs (SCA), CodeQL (SAST)
└────┬─────┘
▼
┌──────────┐
│ build │ spotless:check, mvn clean verify (unit + E2E), artifacts
└────┬─────┘
▼
┌────────────────┐ (только main + push)
│ publish-docker │ multistage build, push GHCR, Trivy image
└────┬───────────┘
▼
┌────────────┐ (только main + push)
│ e2e-docker │ pull образа, Docker E2E
└────┬───────┘
▼
┌──────────┐ (только main + push, self-hosted)
│ deploy │ Ansible playbook → Vagrant VM
└──────────┘

### Триггеры и условия

| Событие | Что запускается |
|---|---|
| `pull_request` | `security` → `build` |
| `push` в любую ветку | `security` → `build` |
| `push` в `main` | полный цикл: `security` → `build` → `publish-docker` → `e2e-docker` → `deploy` |

`publish-docker`, `e2e-docker`, `deploy` имеют условие:

```yaml
if: github.ref == 'refs/heads/main' && github.event_name == 'push'
```

Это гарантирует, что образ публикуется и деплоится только из `main` при push, а не из PR.

### За что отвечает каждый job

**`security`** — проверки безопасности и качества кода:

- **Gitleaks** — поиск секретов в истории репозитория (`fetch-depth: 0`)
- **Hadolint** — статический анализ `Dockerfile`
- **ansible-lint** — статический анализ `ansible/` (IaC)
- **Trivy fs (SCA)** — анализ зависимостей (`pom.xml` и транзитивные)
- **CodeQL (SAST)** — статический анализ Java-кода

**`build`** — сборка и тестирование:

- `mvn -B spotless:check` — проверка форматирования
- `mvn -B clean verify` — компиляция, unit-тесты (Surefire), сборка JAR, E2E (Failsafe)
- Загрузка отчётов (`test-reports`) и JAR (`link-limiter-jar`) как artifacts

**`publish-docker`** — сборка и публикация образа:

- Multistage build (`maven:3.9-eclipse-temurin-17` → `eclipse-temurin:17.0.21.1_2-jre-alpine`)
- Push в GHCR с тегами `sha-<short>` и `latest`
- Trivy image scan

**`e2e-docker`** — E2E против опубликованного образа:

- Pull образа из GHCR
- `mvn failsafe:integration-test failsafe:verify -Dit.test=LinkLimiterE2EIT -Ddocker.image=...`
- Загрузка отчётов (`docker-e2e-reports`)

**`deploy`** — деплой на удалённый сервер:

- Выполняется на **self-hosted runner** (локальная машина, где доступна Vagrant VM)
- Установка Ansible + коллекции `community.docker`
- `ansible-playbook -i ansible/inventory.ini ansible/deploy.yml`
- Ansible подключается по SSH к VM (`127.0.0.1:2222`, пользователь `vagrant`) и выполняет `docker_image` (pull) + `docker_container` (run)


### Почему порядок соответствует жизненному циклу

1. **security** — сначала убеждаемся, что код и инфраструктура безопасны, нет секретов и уязвимостей
2. **build** — только после проверок безопасности собираем и тестируем
3. **publish-docker** — публикуем образ только после успешных тестов
4. **e2e-docker** — проверяем именно опубликованный образ, а не локальный JAR
5. **deploy** — деплоим только проверенный образ

Каждый job зависит от предыдущего через `needs`, поэтому при падении любого этапа дальнейшие не запускаются.

## 3. Registry и теги образа

- **Registry**: GitHub Container Registry (GHCR)
- **Образ**: `ghcr.io/creator-ji/link-limiter`
- **Теги**:
  - `latest` — указатель на последний успешный образ
  - `sha-<short>` — уникальный тег по короткому SHA коммита (например, `sha-f051199`)

`latest` не используется как единственный идентификатор версии — `sha-<short>` однозначно определяет коммит.

Проверить: https://github.com/creator-ji/link-limiter/pkgs/container/link-limiter

## 4. Проверки безопасности

| Тип | Инструмент | Где | Результат |
|---|---|---|---|
| SAST | CodeQL (java) | `security` | ✅ |
| SCA | Trivy fs | `security` | ✅ |
| Secrets | Gitleaks | `security` | ✅ |
| Image | Trivy image | `publish-docker` | ✅ |
| IaC (Dockerfile) | Hadolint | `security` | ✅ |
| IaC (Ansible) | ansible-lint | `security` | ✅ |

Результаты CodeQL доступны в GitHub → Security → Code scanning alerts. Остальные — в логах соответствующих jobs.


## 5. Тесты

- **Unit**: 22 теста (JUnit 5, Surefire) — `mvn test`
- **E2E**: `LinkLimiterE2EIT` — полный сценарий через CLI:
  1. Создать короткую ссылку (URL + лимит 1)
  2. Перейти по ссылке (первый переход — успех)
  3. Повторный переход — отказ по лимиту
  4. Выход
- **Docker E2E**: тот же `LinkLimiterE2EIT`, но с `-Ddocker.image=ghcr.io/...:latest` — запускает `docker run -i` и проверяет сценарий против опубликованного образа

Отчёты сохраняются как artifacts:

- `test-reports` — Surefire + Failsafe из `build`
- `docker-e2e-reports` — Failsafe из `e2e-docker`

## 6. Docker

```dockerfile
# Stage 1: Build
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn dependency:go-offline -B
COPY src ./src
RUN mvn clean package -DskipTests

# Stage 2: Runtime
FROM eclipse-temurin:17.0.21.1_2-jre-alpine
WORKDIR /app
RUN apk upgrade --no-cache
COPY --from=build /app/target/*.jar app.jar
COPY --from=build /app/target/lib ./lib
ENTRYPOINT ["java", "-jar", "app.jar"]
```

- Multistage: Maven и исходники остаются в Stage 1, в runtime только JAR + зависимости
- `apk upgrade --no-cache` — обновление системных пакетов Alpine
- `EXPOSE` не задаётся: приложение консольное, сетевой порт не используется
- Команда запуска: `java -jar app.jar`

## 7. Ansible

- `ansible/inventory.ini` — хост VM (`127.0.0.1:2222`, `vagrant`)
- `ansible/requirements.yml` — коллекция `community.docker`
- `ansible/deploy.yml` — playbook:
  - `community.docker.docker_image` — pull `ghcr.io/creator-ji/link-limiter:latest`
  - `community.docker.docker_container` — запуск контейнера `link-limiter` с `interactive: true`, `tty: true`, `restart_policy: unless-stopped`

**Идемпотентность**: повторный запуск `ansible-playbook` даёт `changed=0` — контейнер не пересоздаётся, если образ и параметры не изменились.


## 8. Подтверждение запуска на сервере

После успешного `deploy`:

```bash
cd ~/vagrant/link-limiter
vagrant ssh -c "docker ps"
vagrant ssh -c "docker logs link-limiter"
```

Контейнер `link-limiter` — `Up`, в логах — меню приложения.

*(вставить скриншот вывода `docker ps` и `docker logs link-limiter`)*

## 9. Идемпотентность Ansible

Повторный запуск pipeline (пустой коммит) → job `deploy` → `PLAY RECAP`:

```
link-limiter-host : ok=3 changed=0 unreachable=0 failed=0
```

*(вставить скриншот лога job deploy с `changed=0`)*

## 10. Ссылки

- **Репозиторий**: https://github.com/creator-ji/link-limiter
- **Успешный запуск pipeline**: https://github.com/creator-ji/link-limiter/actions/runs/52136219190
- **GHCR**: https://github.com/creator-ji/link-limiter/pkgs/container/link-limiter
- **Security → Code scanning**: https://github.com/creator-ji/link-limiter/security/code-scanning

## 11. Сложности

1. **HashiCorp geo-blocking** — `releases.hashicorp.com` возвращал 404 из-за блокировки региона; Vagrant установлен через VPN, затем `.deb` вручную.
2. **Vagrant Cloud 404** — старые URL box `bento/ubuntu-24.04` перестали работать после миграции на HCP; box скачан вручную и добавлен локально.
3. **VirtualBox kernel module** — VirtualBox 7.2.4 не компилировался на ядре 7.0; обновлён до 7.2.24.
4. **ansible-lint не видел community.docker** — коллекция не устанавливалась в окружение линтера; решено установкой `ansible` + `ansible-lint` в одном шаге и `ansible-galaxy install --force`.
5. **`pip install community.docker`** — коллекция Ansible не является PyPI-пакетом; исправлено на `ansible-galaxy collection install`.
6. **Trivy image на Alpine** — HIGH-уязвимости в busybox/openssl/sqlite; добавлен `apk upgrade --no-cache` и обновлён базовый образ.
7. **Self-hosted runner** — GitHub-hosted runner не может достучаться до локальной Vagrant VM; job `deploy` перенесён на self-hosted runner.

## 12. Как запустить локально

```bash
# Сборка и тесты (unit + E2E)
mvn -B spotless:apply
mvn -B clean verify

# Docker
docker build -t link-limiter:local .
docker run --rm -it link-limiter:local

# Ansible (при запущенной Vagrant VM)
ansible-playbook -i ansible/inventory.ini ansible/deploy.yml \
  -e "ansible_ssh_private_key_file=/home/zh-bektemirova/vagrant/link-limiter/.vagrant/machines/default/virtualbox/private_key"
```
