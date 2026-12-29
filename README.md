# Sentinel

[![ci](https://github.com/Blakkbird/sentinel/actions/workflows/ci.yml/badge.svg)](https://github.com/Blakkbird/sentinel/actions/workflows/ci.yml)

**Real-time transaction risk decisioning.** A payment system sends Sentinel a card payment. Sentinel
answers **APPROVE**, **STEP_UP** (ask the customer to verify, for example with an OTP) or **DECLINE**,
and records exactly why. It does not move money; it is the fraud check that sits beside a payment.

Java 21 · Spring Boot 3.5 · PostgreSQL 18 · Redis 7 · React 19 · TypeScript

## The idea

Every decision is stored with the facts the rules saw and what each rule did. That one snapshot is
used three ways:

- **Explain.** Any past decision can be opened and read rule by rule, with the numbers it was based on.
- **Replay.** A rule change can be run against real past decisions before it goes live.
- **Audit.** The version of the rules that made each decision is on record, and never changes.

## What it does

- **Decides payments** through `POST /v1/decisions`, with an API key. Sending the same `transactionId`
  again returns the same decision.
- **Runs eight rules over live counters:** how often a card is used, how much it spends, how busy a
  device is, how many different cards it has tried, and whether a card is on a device it has never used.
- **Tests rules in shadow mode:** a shadow rule runs on real traffic and is recorded, but never changes
  an outcome.
- **Survives a Redis outage** by deciding in a degraded mode with its own fallback rule. If the database
  is down it refuses (503), because it never gives an answer it cannot record.
- **Has a web console:** a live feed, a dashboard, search, a page that explains any decision, a rule
  builder, and the Rule Lab, which shows which past decisions a draft would change.
- **Changes rules safely:** an admin who did not write a change has to approve it. It then goes live with
  no restart, rolls back in one click, and every step is in an audit log the database refuses to edit.

---

## Quick start

With Docker, this is the whole setup. From the repo root:

```bash
docker compose up --build -d
```

The first build takes a few minutes. Then:

| Where | What |
|---|---|
| http://localhost:3000 | The console. Sign in as `analyst` / `sentinel-analyst` or `admin` / `sentinel-admin` |
| http://localhost:8080/swagger-ui.html | The payment API. Click **Authorize** and paste `dev-sentinel-key` |
| http://localhost:8080/actuator/health | Health check |

Send some payments and watch them on the Live page:

```bash
docker compose --profile sim run --rm simulator normal
```

Other commands worth knowing:

```bash
docker compose ps                      # what is running, and whether it is healthy
docker compose logs -f backend         # follow the backend's log
docker compose up --build -d backend   # rebuild after changing Java code
docker compose down                    # stop everything, keep the database
docker compose down -v                 # stop everything and wipe the database
```

**Passwords.** The defaults above are public. To use your own, copy `.env.example` to `.env` and edit it
**before the first start**: accounts and keys are created once, in an empty database, and changing `.env`
later does not change them. To start again with new values, run `docker compose down -v` first.

## A five-minute tour

Use two browser windows, one of them private, so two people can be signed in at once.

1. Start `normal` traffic and open **Live** as `analyst`. Nearly everything is approved.
2. In a second terminal, run the simulator again with `enumeration` in place of `normal`: one device
   trying 25 stolen cards. No single card is used twice, so the card rules see nothing. A shadow rule,
   `DEVICE_MANY_CARDS_1H`, does.
3. Open one of those payments and read why it was decided the way it was.
4. As `analyst`: Rules → New draft. Set `DEVICE_MANY_CARDS_1H` to Active, give the draft a title, save.
   The **Rule Lab** tab replays recent decisions and shows which would now be declined.
5. Send it for approval. As `admin`: review it, then Approve and publish.
6. Run `enumeration` again. It is now declined from the fifth card.
7. Rules → Roll back undoes it. The **Audit** page shows who did what.

The simulator also has `card-testing` and `takeover` attacks: see [simulator/README.md](simulator/README.md).

---

## How it works

```mermaid
flowchart LR
    P[Payment system] -->|"POST /v1/decisions"| F
    subgraph S[Sentinel]
        F[Collect facts] --> E[Run the rules] --> W[Record the decision]
    end
    F <-->|counters| R[(Redis)]
    W --> D[(PostgreSQL)]
    W -->|answer| P
    W -->|live feed| C[Web console]
    C <-->|"search, rules, audit"| D
```

One request, end to end: check the JSON → if this transaction was already decided, return that decision →
update and read the Redis counters → run the rules → save the decision to Postgres → reply.

A rule change moves through these states:

```mermaid
stateDiagram-v2
    direction LR
    [*] --> Draft
    Draft --> Pending: submit
    Pending --> Draft: withdraw
    Pending --> Published: approve (another person)
    Pending --> Rejected: reject
    Draft --> Discarded: discard
```

### Design choices

- **The engine is plain Java.** `engine/` has no Spring, no database and no clock. The same rules and the
  same facts always give the same answer, which is what makes replay trustworthy.
- **Never answer without recording.** The reply is sent only after the row is saved. A unique constraint on
  the transaction id, not application code, is what guarantees one decision per payment.
- **Missing is not zero.** If a counter could not be read, the rules that need it abstain. They never
  treat "unknown" as "no activity".
- **Rules are data.** They are stored as versioned JSON and checked against a catalogue of known facts, so
  a typo is refused when it is saved rather than silently never firing.
- **A new version is swapped in as one step.** Each decision takes the current rule set once, so none
  ever sees a mix of old and new, and none waits for a publish.
- **Money is whole paise** in a `long`, never a floating-point number.

### Known limits

- **"The last minute" is really the current clock minute,** so a burst that crosses the boundary is split
  in two. Smaller buckets would narrow this.
- **Two identical requests at the same instant** get the same decision, but are both counted in Redis.
- **It runs as one process.** The live feed and the rule swap do not reach a second instance yet.
- **API keys are loaded at startup.** There is no screen to create or revoke one.
- **It has not been load tested.** From a laptop to a hosted Postgres in another country, a decision took
  about 300 ms end to end, of which about 8 ms was Sentinel's own work.
- **Spring Boot 3.5 no longer gets free updates,** so a move to Spring Boot 4 is due.

---

## Development setup

Run the app from your IDE, and only the database and counters from Docker:

```bash
docker compose up -d postgres redis
```

You need JDK 21, Node.js 20.19 or newer, and Python 3.11 or newer for the simulator. Maven is not needed:
the wrapper (`mvnw`) downloads it.

**Backend**, from `backend/` (in PowerShell, `.\mvnw` instead of `./mvnw`):

```bash
./mvnw spring-boot:run   # http://localhost:8080; look for "Rule set version 2 is live"
./mvnw verify            # every test
```

The integration tests start their own Postgres and Redis in Docker. Without Docker they are skipped;
CI always runs them.

**Console**, from `console/`, with the backend running:

```bash
npm ci
npm run dev              # http://localhost:5173
```

**Simulator**, from the repo root:

```bash
python simulator/traffic.py          # Windows: py simulator\traffic.py
```

<details>
<summary><b>Without Docker</b></summary>

**Postgres 18.** Open a prompt as the admin user (Windows: "SQL Shell (psql)"; macOS: `psql postgres`;
Linux: `sudo -u postgres psql`) and run:

```sql
CREATE USER sentinel WITH PASSWORD 'sentinel';
CREATE DATABASE sentinel OWNER sentinel;
```

The app creates its own tables on first start.

**Or a hosted Postgres on [Neon](https://neon.tech).** Keep these lines in a script outside the repo and
run it (`. path\to\neon-env.ps1`) in each new terminal:

```powershell
$env:SPRING_PROFILES_ACTIVE = "neon"
$env:SPRING_DATASOURCE_URL = "jdbc:postgresql://HOST/DBNAME?sslmode=require"
$env:SPRING_DATASOURCE_USERNAME = "USER"
$env:SPRING_DATASOURCE_PASSWORD = "PASSWORD"
```

**Redis 7.**

- Windows, inside WSL (Ubuntu): `sudo apt install -y redis-server && sudo service redis-server start`
- macOS: `brew install redis && brew services start redis`
- Linux: `sudo apt install redis-server`

`redis-cli ping` should answer `PONG`. Without Redis the app still runs, in degraded mode.

</details>

<details>
<summary><b>Troubleshooting</b></summary>

- **"Connection refused" on port 5432:** Postgres is not running.
- **"Redis is NOT reachable" in the log:** start Redis. The app keeps working meanwhile.
- **Some decisions come out degraded although Redis is up:** a Redis command gets 50 ms, which can be tight
  under WSL. Set `SPRING_DATA_REDIS_TIMEOUT=200ms` on your own machine.
- **Neon: the first request after a break is slow:** the database was asleep and is waking up.
- **Docker: "port is already allocated":** something already uses 5432, 6379, 8080 or 3000. Stop it, or
  change the left-hand number in the `ports:` line in `docker-compose.yml`.
- **Docker: the console says it cannot reach the server:** the backend is still starting, which takes up to
  a minute the first time. `docker compose ps` shows when it is healthy.
- **Docker: a code change does nothing:** the images hold a built copy. Run `docker compose up --build -d`.
- **`java -version` is not 21:** point `JAVA_HOME` at your JDK 21 folder and open a new terminal.

</details>

## Project structure

```
sentinel/
├── backend/                     the Spring Boot application
│   └── src/main/java/com/runtimeerror/sentinel/
│       ├── engine/              the decision logic: plain Java, no Spring, no database
│       ├── features/            builds the facts about a payment (Redis counters)
│       ├── decision/            the decision flow, and saving to Postgres
│       ├── rules/               rule set versions: JSON format, storage, the live set, approval
│       ├── lab/                 the Rule Lab: replays past decisions through a version
│       ├── audit/               the append-only audit log
│       ├── console/             what the web console calls: search, dashboard, live feed, rule sets
│       ├── security/            sign-in, roles, API keys
│       ├── api/                 the /v1 endpoints and error handling
│       └── config/              hand-wired objects: clock, engine, Redis client options
├── console/                     the web console (React, TypeScript, Vite, Tailwind CSS)
├── simulator/                   sends test payments and attacks (Python, no dependencies)
├── docker-compose.yml           the whole stack
└── .github/                     CI and Dependabot
```

Database tables, created by the Flyway migrations in `backend/src/main/resources/db/migration`. A migration
that has run anywhere is never edited, not even its comments; add the next `V` number instead.

| Table | What it holds |
|---|---|
| `decision_log` | One row per decision: inputs, outcome and reasons, the facts the rules saw, what each rule did |
| `rule_set` | Every version of the rules, as JSON, with its status |
| `rule_set_activation` | Which version was live when; the newest row is live. Append-only |
| `audit_event` | Who did what to the rules, and when. Append-only |
| `app_user`, `api_client` | Console accounts, and the API keys of payment systems |

## API

Payment systems call `/v1` with an `X-Api-Key` header. Swagger UI documents it. For example:

```bash
curl -X POST http://localhost:8080/v1/decisions \
  -H "X-Api-Key: dev-sentinel-key" -H "Content-Type: application/json" \
  -d '{"transactionId": "txn-001", "cardId": "card-42", "deviceId": "dev-7", "merchantId": "mer-1",
       "amountMinor": 150000, "currency": "INR", "occurredAt": "2026-10-15T10:15:30Z"}'
```

`amountMinor` is in paise, so 150000 is Rs 1,500.

| Method | Path | What it does |
|---|---|---|
| POST | `/v1/decisions` | Decide a payment |
| GET | `/v1/decisions/{transactionId}` | The stored explanation of a decision |
| GET | `/v1/rules/active` | The rules in use, in readable form |
| GET | `/v1/features` | Every fact a rule can use |

<details>
<summary><b>The console's own endpoints</b> (session cookie, after signing in)</summary>

| Method | Path | What it does |
|---|---|---|
| POST | `/api/auth/login`, `/api/auth/logout` | Sign in and out |
| GET | `/api/auth/me` | Who is signed in |
| GET | `/api/decisions` | Search: `q` (any id), `outcome`, `degraded`, `shadowChanges`, `cursor`, `limit` |
| GET | `/api/decisions/{transactionId}` | One decision, explained rule by rule |
| GET | `/api/dashboard?window=15m\|1h\|24h` | Totals, compute time, decisions over time, top rules |
| GET | `/api/stream/decisions` | Live feed of decisions and of rule versions going live (Server-Sent Events) |
| GET | `/api/rules/active`, `/api/features` | The same as under `/v1`, for the console |
| GET | `/api/rule-sets`, `/api/rule-sets/{version}` | All versions, or one with what you may do to it |
| POST | `/api/rule-sets` | Start a draft (a copy of the live rules, or of `from`) |
| PUT | `/api/rule-sets/{version}` | Save a draft: `revision`, `title`, `rules` |
| POST | `/api/rule-sets/{version}/{step}` | `submit`, `withdraw`, `discard`; admins: `approve`, `reject`, `activate` (rollback) |
| GET | `/api/rule-sets/{version}/replay?decisions=1000` | Rule Lab: this version against the live rules |
| GET | `/api/audit` | The audit log, newest first |

`/actuator/health` is public; the other actuator endpoints are for admins.

</details>

## Credits

Built by [Gurkirpa Singh Sarao](https://github.com/Blakkbird) with Harkamal Singh and Dhruv Srivastava as a
university team project at TIET, Patiala. Now maintained by Gurkirpa.
