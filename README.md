[![CI](https://github.com/harsh1854/Notification_Project./actions/workflows/ci.yml/badge.svg)](https://github.com/harsh1854/Notification_Project./actions/workflows/ci.yml)

# Notification System

An asynchronous notification backend built with **Java 17, Spring Boot, Apache Kafka, PostgreSQL and Redis**.

A client sends a REST request. The API publishes an event to Kafka and returns immediately. A consumer processes the event, checks the recipient's channel preference, sends the notification, and records the outcome in PostgreSQL so clients can query its status.

> **Status:** Portfolio / learning project. It runs end to end locally and on a single AWS EC2 instance with Docker Compose. See [Known limitations](#known-limitations) for what it does not do.

---

## Features

- **REST API** to submit a notification and to query its processing status.
- **Event-driven processing** with Kafka (`notification-events`, 3 partitions).
- **Idempotent consumer:** an atomic PostgreSQL `INSERT ... ON CONFLICT DO NOTHING` claim prevents duplicate processing of the same event ID.
- **Failure handling:**
  - Kafka retry with `FixedBackOff(1000L, 2L)` (initial attempt plus 2 retries, 3 attempts total).
  - Dead Letter Topic `notification-events-dlt` for events that still fail.
  - Application-level replay of notifications stored as `FAILED`.
- **Real email delivery** through SMTP (Spring `JavaMailSender`).
- **Per-recipient, per-channel preferences** stored in PostgreSQL and cached in Redis (10-minute TTL, invalidated after commit). A missing preference counts as disabled, and the notification is recorded as `SKIPPED`.
- **Validation** of incoming requests with structured `400` error responses.
- **Dockerized** with a multi-stage `Dockerfile` and a Docker Compose setup.

### Channels

| Channel | Behavior |
| --- | --- |
| `EMAIL` | Real delivery through SMTP |
| `SMS` | Simulated (no provider integration) |
| `PUSH` | Simulated (no provider integration) |

---

## Architecture

```text
Client
  |
  v
REST API (NotificationController)
  |
  v
NotificationService  --->  Kafka topic: notification-events (3 partitions)
                                   |
                                   v
                          NotificationConsumer (group: notification-group)
                                   |
                                   v
                  NotificationProcessingService  <-->  PostgreSQL (status)
                                   |
                                   v
                          NotificationDispatcher
                      (preference check: Redis -> PostgreSQL)
                                   |
                  +----------------+----------------+
                  v                v                v
             EmailSender       SmsSender        PushSender
             (SMTP, real)     (simulated)      (simulated)

On repeated failure:
  DefaultErrorHandler (1s backoff, 2 retries)
      -> DeadLetterPublishingRecoverer -> notification-events-dlt
```

### Notification statuses

| Status | Meaning |
| --- | --- |
| `PROCESSING` | Event claimed by a consumer |
| `PROCESSED` | Dispatched successfully |
| `SKIPPED` | Recipient has the channel disabled (or no preference set) |
| `FAILED` | Dispatch threw an error; can be replayed |

---

## Tech stack

- Java 17, Maven
- Spring Boot 4.1.x (Web, Validation, Data JPA, Kafka, Data Redis, Mail)
- Apache Kafka (KRaft mode, single broker)
- PostgreSQL 16
- Redis 7
- Docker and Docker Compose
- JUnit and Mockito for tests

---

## API

Base path: `/api`. The examples below use port `8080` (the Docker setup). Use whatever `server.port` your local configuration sets.

### Submit a notification

`POST /api/notifications`

```json
{
  "recipient": "user@example.com",
  "message": "Your order has been placed",
  "channel": "EMAIL"
}
```

Response (the request was accepted and published to Kafka):

```json
{
  "success": true,
  "message": "Notification accepted for processing",
  "recipient": "user@example.com",
  "channel": "EMAIL"
}
```

An accepted response does not mean the notification was delivered. Delivery happens asynchronously.

Invalid input (for example a malformed email) returns `400`:

```json
{
  "message": "Validation failed",
  "errors": { "recipient": "Recipient must be a valid email address" },
  "status": 400
}
```

### Get notification status

`GET /api/notifications/{id}`

```json
{
  "id": "e8a3952f-f35a-4836-930a-902a5be3e8f8",
  "processedAt": "2026-12-11T12:26:36.38659",
  "status": "SKIPPED"
}
```

An unknown ID returns `404`.

### Manage preferences

A recipient must have the channel **enabled** before anything is sent.

```text
PUT /api/preferences?recipient=user@example.com&channel=EMAIL&enabled=true
GET /api/preferences?recipient=user@example.com&channel=EMAIL
```

`GET` returns `true` or `false`. A recipient with no stored preference returns `false`.

### Quick try

```bash
# 1. Enable EMAIL for the recipient
curl -X PUT "http://localhost:8080/api/preferences?recipient=user@example.com&channel=EMAIL&enabled=true"

# 2. Send a notification
curl -X POST http://localhost:8080/api/notifications \
  -H "Content-Type: application/json" \
  -d '{"recipient":"user@example.com","message":"Hello","channel":"EMAIL"}'
```

The request response does not include the notification ID. Find it in the application logs (`Notification skipped ... ID: ...`) or in the `processed_notifications` table, then call `GET /api/notifications/{id}`.

---

## Getting started

### Prerequisites

- Docker and Docker Compose
- For running or testing outside Docker: JDK 17
- An SMTP account for real email. For Gmail, create an **app password** (requires 2-Step Verification). Never use your normal account password.

### 1. Clone

```bash
git clone <your-repo-url>
cd <repo-folder>
```

### 2. Create `application.properties`

`src/main/resources/application.properties` is **not committed** in this repo, because it is environment-specific. Create it with the following contents (this version is for the Docker Compose setup, where services are reached by name):

```properties
spring.application.name=notification
server.port=8080

# PostgreSQL
spring.datasource.url=${SPRING_DATASOURCE_URL}
spring.datasource.username=${DB_USERNAME}
spring.datasource.password=${DB_PASSWORD}
spring.jpa.hibernate.ddl-auto=update
spring.jpa.open-in-view=false

# Kafka
spring.kafka.bootstrap-servers=kafka:29092
spring.kafka.producer.key-serializer=org.apache.kafka.common.serialization.StringSerializer
spring.kafka.producer.value-serializer=org.springframework.kafka.support.serializer.JacksonJsonSerializer
spring.kafka.consumer.group-id=notification-group
spring.kafka.consumer.auto-offset-reset=earliest
spring.kafka.consumer.key-deserializer=org.springframework.kafka.support.serializer.ErrorHandlingDeserializer
spring.kafka.consumer.value-deserializer=org.springframework.kafka.support.serializer.ErrorHandlingDeserializer
spring.kafka.consumer.properties[spring.deserializer.key.delegate.class]=org.apache.kafka.common.serialization.StringDeserializer
spring.kafka.consumer.properties[spring.deserializer.value.delegate.class]=org.springframework.kafka.support.serializer.JacksonJsonDeserializer
spring.kafka.consumer.properties[spring.json.value.default.type]=com.harsh.notification.messaging.NotificationEvent
spring.kafka.consumer.properties[spring.json.trusted.packages]=com.harsh.notification.messaging

# Redis
spring.data.redis.host=redis
spring.data.redis.port=6379

# SMTP (credentials come from environment variables)
spring.mail.host=${SPRING_MAIL_HOST}
spring.mail.port=${SPRING_MAIL_PORT:587}
spring.mail.username=${SPRING_MAIL_USERNAME}
spring.mail.password=${SPRING_MAIL_PASSWORD}
spring.mail.properties.mail.smtp.auth=true
spring.mail.properties.mail.smtp.starttls.enable=true
```

### 3. Create `.env`

Create a `.env` file next to `compose.yaml`. **Do not commit it.**

```env
DB_USERNAME=notification_user
DB_PASSWORD=<choose-a-strong-password>
SPRING_MAIL_HOST=smtp.gmail.com
SPRING_MAIL_PORT=587
SPRING_MAIL_USERNAME=<your-email>
SPRING_MAIL_PASSWORD=<your-smtp-app-password>
```

### 4. Build and run

```bash
docker compose up -d --build
docker compose ps
docker compose logs --tail 40 app
```

Docker Compose starts four containers: the app, Kafka, PostgreSQL and Redis. Only the app's port `8080` is published; Kafka, PostgreSQL and Redis stay on the internal Compose network.

The first build downloads Maven dependencies and images, so it can take several minutes. Compose builds the app image, which needs a recent Docker Buildx plugin (0.17.0 or newer).

### 5. Try it

Use the commands in [Quick try](#quick-try).

---

## Configuration reference

| Variable | Purpose |
| --- | --- |
| `SPRING_DATASOURCE_URL` | JDBC URL (Compose sets it to the `postgres` service) |
| `DB_USERNAME`, `DB_PASSWORD` | PostgreSQL credentials (also used to create the database container) |
| `SPRING_MAIL_HOST`, `SPRING_MAIL_PORT` | SMTP server and port |
| `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD` | SMTP credentials |

Redis cache key format: `notification-preference:<recipient>:<channel>`.

Kafka topics: `notification-events` (3 partitions, replication factor 1) and `notification-events-dlt` (3 partitions, to match the source topic).

---

## Reliability behavior

- **Idempotency:** An event ID that is already `PROCESSED` is skipped. The claim is an atomic database insert, so concurrent consumers cannot both claim the same ID.
- **Retry and DLT:** A failing listener is retried with a 1-second fixed backoff (3 attempts in total), then the record is published to `notification-events-dlt`.
- **`FAILED` replay:** If a redelivered event finds status `FAILED`, it moves back to `PROCESSING` and is dispatched again. This is separate from Kafka retry.
- **Cache consistency:** PostgreSQL is the source of truth for preferences. The Redis key is deleted after the updating transaction commits.

---

## Testing

The project includes unit tests (for example the consumer logic) and Kafka-backed integration tests covering:

- successful processing and duplicate handling,
- `FAILED` notification recovery,
- retry count and publication to the DLT,
- preference handling.

Run them with:

```bash
./mvnw test
```

Integration tests need the infrastructure available (Kafka, PostgreSQL, and a test database such as `notification_test_db`). Check the test configuration for exact settings.

Three optional tests for Redis-unavailable fallback are intentionally skipped.

---

## Deployment (AWS EC2)

The application has been deployed and verified on a single AWS EC2 instance using Docker Compose:

- EC2 in Mumbai (`ap-south-1`), Amazon Linux 2023, 2 vCPU and about 8 GB RAM.
- Multi-stage Docker build; Compose runs the app, Kafka (KRaft), PostgreSQL (with a named volume and health check) and Redis.
- Secrets are supplied from a `.env` file kept out of version control.
- SSH is restricted to a single IP, and only the app port is published by Compose.

Verified on the server: application startup, Kafka consumer partition assignment, request validation, the preference gate, Redis cache hit and miss, PostgreSQL status records, the status endpoint (including `404` for unknown IDs), and real email delivery.

Not set up: a public domain or HTTPS, CI/CD, monitoring, or high availability.

---

## CI/CD

- GitHub Actions runs on every push: PostgreSQL, Redis and Kafka are started on the runner, then `./mvnw verify` builds and tests the project.
- On pushes to `master`, after tests pass, a Docker image is built and published to GitHub Container Registry (`ghcr.io/harsh1854/notification-system`).
- Deployment to EC2 is still manual (SSH and Docker Compose).

---


## Known limitations

- **Delivery is at-least-once, not exactly-once.** If the app crashes after the email provider accepts a message but before `PROCESSED` is stored, a replay can send it again.
- **SMS and PUSH are simulated.**
- A crash can leave a notification stuck in `PROCESSING`; automatic recovery is not implemented.
- No DLT inspection or replay tooling.
- Producer send-result handling is not implemented or not verified; an accepted API response does not guarantee the broker acknowledged the event.
- Behavior when Redis is unavailable is not tested.
- No concurrency stress tests; no complete observability setup (metrics, tracing, alerts).
- Single Kafka broker with replication factor 1; not highly available.
- `ddl-auto=update` is used instead of schema migrations.
- No authentication or rate limiting on the API.

## Future improvements

- Producer send callbacks and a transactional outbox.
- Lease or timeout recovery for stuck `PROCESSING` notifications.
- Exponential backoff and retryable versus non-retryable error classification.
- DLT replay tooling and consumer-lag monitoring.
- HTTPS with a reverse proxy, CI/CD, managed data services, and a secrets manager.
- Real SMS and push providers if needed.

---

## Author

Harsh Sharma
