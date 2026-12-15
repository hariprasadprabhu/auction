# Railway Cost Optimization Report

Date: 2026-12-15

## Billing Summary

From the billing breakdown:

- Memory usage: 26,315.13 GB-minutes, costing $6.0915
- CPU usage: 95.03 vCPU-minutes, costing $0.0440
- Egress: 0.09 GB, costing $0.0043
- Volume: 14,988 GB-minutes, costing $0.0520
- Subtotal usage: $6.19
- Included credit: $5.00
- Current bill: $6.19
- Estimated over-credit amount: approximately $1.19

Memory accounts for 98.4% of usage charges.

For a 30-day billing period, the average recorded memory usage is approximately:

```text
26,315.13 GB-minutes / 43,200 minutes = 0.609 GB
```

This indicates approximately 609 MB average measured memory usage, although the value will vary by service and billing interval.

## Implemented Configuration Fix

`railway.json` previously configured:

```json
"startCommand": "java -jar app.jar"
```

That could bypass the JVM tuning in `Dockerfile`.

The start command override was removed. Railway will now use the Dockerfile `ENTRYPOINT`, including:

- Container-aware heap sizing
- G1 GC
- String deduplication
- 256 KB thread stacks
- 192 MB metaspace limit
- Virtual-thread support in Spring

The Railway deployment health check was also set to:

```text
/api/actuator/health
```

The deployed image must be rebuilt; changing this configuration alone does not lower an already-running service immediately.

## Highest-Value Cost Actions

### 1. Set the backend service to 512 MB in Railway

In Railway:

1. Open the backend service.
2. Open **Settings** or **Resources**.
3. Set memory to 512 MB.
4. Leave replica count at 1 unless traffic or availability requires otherwise.

The Dockerfile uses `-XX:MaxRAMPercentage=50.0`, giving an approximately 256 MB maximum heap when the container is limited to 512 MB.

Do not use 256 MB service memory initially: a Spring Boot application, metaspace, threads, and native memory can exceed it.

### 2. Keep exactly one backend replica

Multiple replicas multiply memory usage and the bill. Railway should show 1 replica unless a separate scaling configuration is enabled.

For occasional traffic spikes, the safer options are:

- Keep one instance and enable virtual threads.
- Scale vertically to 512 MB only if needed.
- Add a second replica only for availability or measured CPU saturation, not merely for memory.

### 3. Remove unused services and volumes

In the Railway project:

- Delete unused preview/development deployments.
- Remove duplicate backend or frontend services.
- Remove unused database services.
- Remove unused volumes.

Volume cost is only $0.052 in this billing period, so volume cleanup has low savings compared with memory.

Do not delete a database volume unless a backup exists and the data is no longer required.

### 4. Confirm only the backend uses the 609 MB average

Open Railway **Observability / Metrics** and compare memory per service:

- Backend Spring Boot service
- PostgreSQL or other database service
- Frontend static service
- Volume-backed service

The screenshot shows aggregate memory usage, not per-service memory. Identify the service consuming the majority before changing database or frontend infrastructure.

### 5. Avoid adding another database inside Railway

The application is already configured for an external or Railway PostgreSQL database. Running both Neon and Railway PostgreSQL, or adding another database service, duplicates cost and infrastructure.

Use one database service only.

## What Is Not Worth Optimizing

- CPU usage: only $0.044 for this period.
- Egress: only $0.0043.
- Volume: only $0.052.
- Scheduled monitoring activity is negligible compared with keeping the JVM continuously running.

CPU and network usage are not the main billing problem.

## Expected Savings

If the JVM startup and service sizing reduce average application memory from 609 MB to 400-450 MB:

- Memory cost may decrease by roughly $2-$3 per month.
- This could bring the total to near or below the $5 credit.

Actual savings require Railway memory metrics after deploying the Dockerfile changes.

## Verification Checklist

1. Redeploy the backend after the `railway.json` change.
2. Verify the Railway logs show Java 21 startup.
3. Confirm the JVM command in logs or process metadata is using container-aware memory settings.
4. Set 512 MB service memory.
5. Confirm replica count is 1.
6. Run the existing health endpoint:

```text
/api/actuator/health
```

7. Run auction, player, WebSocket, and database operations.
8. Measure memory after 24 hours and after a traffic spike.
9. Check billing again after a full 30-day period.

## Regression Risks

- Reducing heap below the application's real working-set size can cause GC pressure or `OutOfMemoryError`.
- Virtual-thread and Hikari changes require database and WebSocket load testing.
- `open-in-view=false` requires lazy-loading endpoint testing.
- Production `ddl-auto=validate` requires the database schema to match entities exactly.

## Deployment 403 Health-Check Fix

The Railway 403 retries indicated that the health check reached the application but was blocked by Spring Security.

Changed:

- `SecurityConfig` now permits `/api/health`, `/health`, `/actuator/**`, and `/api/actuator/**` for unauthenticated GET requests.
- `railway.json` now uses `/api/health` instead of `/api/actuator/health`.
- `Dockerfile` now checks `/api/health`.
- Railway health-check timeout was raised to 300 seconds for Java startup.

Verify after redeploy:

```text
https://YOUR-RAILWAY-DOMAIN/api/health
```

Expected result: HTTP 200 with:

```json
{"status":"UP","message":"Application is running"}
```
