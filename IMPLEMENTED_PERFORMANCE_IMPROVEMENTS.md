# Implemented Performance Improvements

Date: 2026-12-15

## Summary

Implemented the low-risk, high-impact baseline memory improvements for Java 21 and Spring Boot 3.4.5.

## Files Changed

### Dockerfile

- Replaced the ineffective `JAVA_OPTS`-only setup with an explicit `ENTRYPOINT`.
- Added container-aware heap sizing for a 512 MB container:
  - `InitialRAMPercentage=25.0`
  - `MaxRAMPercentage=50.0`
  - `MaxMetaspaceSize=192m`
- Added `-Xss256k`, G1 GC, string deduplication, and `ExitOnOutOfMemoryError`.
- Changed the health check to use `wget` and `/api/actuator/health`.

For a 1 GB container, use `MaxRAMPercentage=60.0` instead.

### src/main/resources/application.yml

- Enabled virtual threads:
  - `spring.threads.virtual.enabled=true`
- Reduced default Tomcat platform-thread limits:
  - `max-threads: 100`
  - `min-spare-threads: 5`
  - `accept-count: 50`
- Reduced Hikari defaults:
  - `maximum-pool-size: 15`
  - `minimum-idle: 3`
  - `connection-timeout: 10000`
- Disabled Open Session in View:
  - `spring.jpa.open-in-view=false`

### src/main/resources/application-prod.yml

- Reduced production Tomcat limits to 100/5/50.
- Reduced production Hikari pool to 15 with 3 idle connections.
- Set `connection-timeout` to 10 seconds.
- Changed production `ddl-auto` to `validate`.
- Disabled SpringDoc OpenAPI and Swagger UI in production.

Do not enable `ddl-auto=validate` until the production database schema is confirmed to match the entities.

### src/main/java/com/bid/auction/repository/PlayerRepository.java

Added a tournament-scoped bulk lookup:

```java
List<Player> findByTournamentIdAndIdIn(Long tournamentId, List<Long> ids);
```

This prevents bulk approve/reject operations from loading players from every tournament.

### src/main/java/com/bid/auction/service/PlayerService.java

- Replaced both global `playerRepository.findAll()` bulk approve/reject operations with `findByTournamentIdAndIdIn(...)`.
- Removed unused bulk-operation tournament lookups.
- Added `@Transactional(readOnly = true)` to `getAllByTournament(...)`.
- Removed the unused `Lazy` import.

### src/main/java/com/bid/auction/service/AuctionPlayerService.java

- Added `@Transactional(readOnly = true)` to `getAllByTournament(...)`.

### src/main/java/com/bid/auction/service/TournamentService.java

- Added `@Transactional(readOnly = true)` to `getAll(...)`.

### src/main/java/com/bid/auction/service/TeamPurseService.java

- Added `@Transactional(readOnly = true)` to `getAllTeamPurses(...)`.

### src/main/java/com/bid/auction/util/RequestQueueManager.java

- Constructor now accepts the configured queue size instead of always allocating 1000 entries.
- Added a stored `queueCapacity` value.
- Queue utilization and queue statistics now use the actual configured capacity.

### src/main/java/com/bid/auction/util/ConnectionPoolResilienceManager.java

- Reduced connection health validation scheduling from 15 seconds to 60 seconds.
- The pool cleanup schedule remains at 30 seconds while degraded.

### src/main/java/com/bid/auction/config/DatabaseResilienceConfig.java

- Removed `spring-retry` enablement references.

### pom.xml

- Removed the unused `spring-retry` dependency.
- The custom database retry aspect remains responsible for the existing retry behavior.

## Validation

- Java 21 JDK was used for compilation.
- Maven test compilation passed.
- Maven test execution passed with 0 tests discovered.
- Maven package build succeeded.

Commands used:

```text
JAVA_HOME=C:\Users\Prans\.jdks\openjdk-21.0.2
.\mvnw.cmd test
.\mvnw.cmd clean package -DskipTests
```

## Required Follow-Up Testing

1. Load-test virtual threads with concurrent database and WebSocket traffic.
2. Exercise public and authenticated player/tournament/team list endpoints after `open-in-view=false`.
3. Test player approve-all and reject-all across tournaments.
4. Confirm the pool has no exhaustion or latency regression at the spike concurrency level.
5. Verify production schema compatibility before relying on `ddl-auto=validate`.
6. Check RSS and heap usage in a real 512 MB container; adjust `MaxRAMPercentage` if needed.
