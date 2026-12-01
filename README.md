# Enterprise Store Trend Analytics System: Backend

Multi-tenant retail analytics API built with Java 21, Spring Boot, Spring Security (JWT), Spring Data JPA, PostgreSQL and Flyway.

**The backend is feature-complete: roadmap Phases 1 to 9** (foundation, authentication, enterprise management, stores, user management, store assignments, categories and products, inventory and stock movements, sales and voids, CSV sales import, analytics, forecasts, CSV and PDF reports, and security hardening).
The React frontend is next.

## Prerequisites

- JDK 21
- Maven 3.9+
- Docker (for the local database and for the integration tests)

## Database details

| Setting | Value |
| --- | --- |
| Database name | `store_analytics` |
| User | `store_app` |
| Password | set in the git-ignored `.env` file (`DB_PASSWORD`) |
| Host and port | `localhost:5432` |
| JDBC URL | `jdbc:postgresql://localhost:5432/store_analytics` |

The password lives in `.env`, which both `docker compose` and the Spring Boot app read, so it is never written into a committed file.
If you started the database before setting the password, PostgreSQL keeps the old one inside its Docker volume. Reset it with `docker compose down -v` (this deletes the local data) and `docker compose up -d`.

## Run it

```bash
docker compose up -d                              # PostgreSQL on localhost:5432
SPRING_PROFILES_ACTIVE=dev mvn spring-boot:run    # dev profile supplies a JWT secret and a bootstrap admin
```

The dev profile creates a Platform Administrator on first start: `admin@local.test` / `ChangeMe123!`.
Swagger UI: <http://localhost:8080/swagger-ui.html> · Health: <http://localhost:8080/actuator/health>

For anything other than local development, set these environment variables instead of using the dev profile:
`JWT_SECRET` (32+ characters), `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `PLATFORM_ADMIN_EMAIL`, `PLATFORM_ADMIN_PASSWORD`.
The application refuses to start without a valid `JWT_SECRET`.

## Try it

```bash
# 1. Log in as the platform administrator
TOKEN=$(curl -s localhost:8080/api/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"admin@local.test","password":"ChangeMe123!"}' | jq -r .accessToken)

# 2. Create an enterprise together with its first Enterprise Administrator
curl -s localhost:8080/api/enterprises -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{
  "name": "Sunrise Retail", "email": "info@sunrise.example.com", "currencyCode": "ZAR",
  "admin": {"fullName": "Sipho Dlamini", "email": "sipho@sunrise.example.com", "password": "Str0ngPassw0rd!"}
}'

# 3. Log in as that enterprise administrator and read your own enterprise
```

## Run the tests

```bash
mvn test        # JwtServiceTest runs anywhere; the integration tests share one PostgreSQL container via Testcontainers (Docker required)
```

## Run everything in containers

```bash
cp .env.example .env        # then fill in JWT_SECRET (32+ random characters), PLATFORM_ADMIN_EMAIL/PASSWORD, CORS_ALLOWED_ORIGINS
docker compose --profile full up --build
```

The `full` profile builds the image from the `Dockerfile` (multi-stage, runs as a non-root user) and starts the API with the `prod` profile next to PostgreSQL. A plain `docker compose up -d` still starts only the database for local development.
GitHub Actions (`.github/workflows/ci.yml`) runs `mvn verify`, including the Testcontainers integration tests, on every push and pull request, and checks that the Docker image builds. Dependabot is set up for Maven, Docker and Actions updates.

## Before going live

1. Set `JWT_SECRET` (32+ random characters), database credentials, and the first `PLATFORM_ADMIN_*` credentials from a secret store, never from the repository. Remove the bootstrap credentials after the first start.
2. Provide a real `PasswordResetNotifier` (email) and set `PASSWORD_RESET_URL` to your frontend.
3. Set `CORS_ALLOWED_ORIGINS` to your frontend's origin only.
4. Terminate HTTPS in front of the API (reverse proxy or platform load balancer). If the proxy is yours, set `FORWARD_HEADERS_STRATEGY=native` so audit entries and rate limits see real client IPs.
5. Back up the PostgreSQL database and test a restore. Run the application with a database user that cannot alter the schema once Flyway has migrated (or run migrations from a separate user).
6. Decide an audit-log retention period. The table is append-only by design, so purging needs a deliberate, privileged database operation.
7. Run `mvn test` and read the integration test results before the first deployment.

## Endpoints (so far)

Roles: **PA** Platform Admin, **EA** Enterprise Admin, **SM** Store Manager, **BA** Business Analyst, **SU** Staff User.
Everything below `/api/stores`, `/api/users`, `/api/categories`, `/api/products`, `/api/inventory`, `/api/stock-movements`, `/api/sales`, `/api/imports`, `/api/analytics`, `/api/forecasts` and `/api/reports` is scoped to the caller's own enterprise; ids from other enterprises return 404.

| Method | Path | Access |
| --- | --- | --- |
| POST | `/api/auth/login` | Public. Returns a short-lived access token and a single-use refresh token |
| POST | `/api/auth/refresh` | Public (needs a valid refresh token). Returns a new access and refresh token |
| POST | `/api/auth/logout` | Public (needs the refresh token). Ends that session |
| POST | `/api/auth/forgot-password` | Public. Always answers 202, whether or not the email has an account |
| POST | `/api/auth/reset-password` | Public (needs the emailed token). Sets a new password and ends all sessions |
| POST | `/api/auth/change-password` | Any signed-in user. Ends all sessions, including the current one |
| GET | `/api/auth/me` | Any signed-in user (profile plus accessible stores) |
| GET | `/api/audit-logs` | EA (own enterprise); PA (platform events only). Filters: `action`, `userId`, `from`, `to` |
| POST | `/api/enterprises` | PA (creates the enterprise and its first admin) |
| GET | `/api/enterprises` | PA (paged) |
| GET | `/api/enterprises/{id}` | PA, or the EA of that enterprise |
| PUT | `/api/enterprises/{id}` | PA (also suspends or reactivates an enterprise) |
| POST | `/api/stores` | EA |
| GET | `/api/stores`, `/api/stores/{id}` | EA (all stores); SM, BA and SU (assigned stores only; read-only for SU so sale screens can show store names) |
| PUT | `/api/stores/{id}` | EA |
| PATCH | `/api/stores/{id}/status` | EA (ACTIVE or INACTIVE) |
| POST, GET | `/api/stores/{storeId}/users` | EA (assign a user; list assigned users) |
| DELETE | `/api/stores/{storeId}/users/{userId}` | EA (remove an assignment) |
| POST, GET | `/api/users` | EA (create; paged list) |
| GET, PUT | `/api/users/{id}` | EA (view; update name, role, active) |
| POST | `/api/users/{id}/reset-password` | EA |
| POST, PUT, DELETE | `/api/categories`, `/api/categories/{id}` | EA (delete only when the category has no products) |
| GET | `/api/categories`, `/api/categories/{id}` | EA, SM, BA, SU |
| POST, PUT | `/api/products`, `/api/products/{id}` | EA (PUT also activates or deactivates) |
| GET | `/api/products`, `/api/products/{id}` | EA, SM, BA, SU (cost price hidden from SU) |

| GET | `/api/inventory` | EA (all stores); SM and SU (assigned stores). Filters: `storeId`, `productId`, `q`, `lowStock` |
| POST | `/api/inventory/adjustments` | EA; SM (assigned stores). Types: RESTOCK, ADJUSTMENT, RETURN |
| PUT | `/api/inventory/reorder-level` | EA; SM (assigned stores) |
| GET | `/api/stock-movements` | EA; SM (assigned stores). Filters: `storeId`, `productId`, `type`, `from`, `to` |

| POST | `/api/sales` | EA; SM and SU (assigned stores) |
| GET | `/api/sales`, `/api/sales/{id}` | EA (all stores); SM, BA, SU (assigned stores). Filters: `storeId`, `status`, `q`, `from`, `to` |
| POST | `/api/sales/{id}/void` | EA; SM (assigned stores). A reason is required |

| POST | `/api/imports/sales` | EA; SM (assigned stores). Multipart upload, see below |
| GET | `/api/imports`, `/api/imports/{id}` | EA (all uploads); SM (own uploads). `{id}` includes the row-level error report |

| GET | `/api/analytics/summary` | EA (all stores); SM, BA (assigned stores) |
| GET | `/api/analytics/trends` | same. `granularity` = DAY, WEEK or MONTH |
| GET | `/api/analytics/stores` | same. One row per visible store |
| GET | `/api/analytics/products` | same. `direction` = TOP or LOW, `rankBy` = REVENUE or UNITS, `limit` |
| GET | `/api/analytics/categories` | same. Category contribution with share of revenue |
| GET | `/api/analytics/inventory` | same. Stock levels, stock value, lowest-stock items |

Analytics parameters: `from` (inclusive) and `to` (exclusive) as ISO-8601 instants, default the last 30 days, maximum five years; optional `storeId`.

| POST | `/api/forecasts/generate` | EA; BA (assigned stores). Body: `storeId`, optional `horizonDays` (1 to 30, default 14) |
| GET | `/api/forecasts` | EA (all stores); SM, BA (assigned stores). Latest forecast per store and date. Filters: `storeId`, `from`, `to` (dates) |
| GET | `/api/forecasts/accuracy` | same. `storeId` (required), `days` (default 30): past forecasts against real sales |
| GET | `/api/reports/sales` | EA (all stores); SM, BA (assigned stores). `format` = CSV or PDF, plus `from`, `to`, `storeId` |

Product search: `GET /api/products?q=cola&categoryId=3&active=true&page=0&size=20&sort=name,asc`.
`q` matches name or SKU (contains, case-insensitive). Unknown sort fields return 400.

Errors use RFC 7807 problem details. Validation failures return `errors` keyed by field name.

## Design decisions

- **No public registration.** The design document listed `POST /api/auth/register`, which conflicted with Platform Administrators creating enterprises (Open Issue 3). Enterprises and their first admin are created together by a Platform Administrator.
- **Tenant and role come from the database, never from the token.** The JWT carries only the user id. The filter loads the user on every request, so deactivating a user or suspending an enterprise takes effect immediately.
- **Tenant guard.** `CurrentUser.enterpriseId()` is the one source for scoping queries. Every tenant-owned repository query added in later phases must filter by it. `TenantGuard` backs `@PreAuthorize` checks on path ids.
- **Store access.** Enterprise Administrators see every store of their enterprise; all other roles see only stores they are assigned to (`StoreAccessService`). Later phases (inventory, sales, analytics) must call it before returning store-level data. Staff Users have no store-management access; they learn their stores from `GET /api/auth/me`.
- **Same-tenant database constraints.** `store_users` references `(store_id, enterprise_id)` and `(user_id, enterprise_id)`, so the database itself rejects links across enterprises, even if application code has a bug.
- **Lock-out protection.** An administrator cannot change their own role or deactivate their own account. Store codes are permanent, stored upper-case, and unique per enterprise.
- **Catalogue rules.** SKUs are stored upper-case, unique per enterprise and permanent. Category names are unique per enterprise ignoring case. Products are deactivated, never deleted, because past sales must keep pointing at them. Price changes affect future sales only; each sale line will store its own price and cost snapshot (Phase 6).
- **Cost prices are margin data.** Staff Users can read products and selling prices, but `costPrice` comes back as null for them. Managers and analysts see it. Say if you want a different rule.
- **Stock can never go negative or be overwritten.** Every change goes through `InventoryService.applyMovement`, which takes a row lock on the balance, rejects anything that would drop below zero (409), updates the balance and writes the movement in one transaction. A database CHECK constraint and an optimistic-locking version column back this up. The sales module (Phase 6) will call the same method, so a sale's stock changes are atomic with the sale.
- **Append-only history.** Movements are only ever inserted. Each records the signed change and the balance right after it (`quantity_after`), so the history can always be audited against the current balance.
- **Movement rules.** RESTOCK and RETURN must be positive. ADJUSTMENT may be negative (loss, damage, count correction) and requires a note. SALE movements are reserved for the sales module.
- **Balance rows appear on first use.** A product has no inventory row in a store until its first restock, adjustment or reorder level. An out-of-stock row (quantity at or below the reorder level, including 0 and 0) counts as low stock.
- **Analysts and inventory.** Per the permission matrix, Business Analysts have no direct access to inventory endpoints. They will see inventory insights through the analytics endpoints (Phase 7).
- **Sales are atomic.** `SalesService.create` writes the sale, its lines and the stock movements in one transaction through `InventoryService`. If any line lacks stock the whole sale is rolled back (409): no sale, no movements, and no receipt number consumed.
- **The server decides prices.** Clients send only product ids and quantities. Each line stores the product's selling and cost price at that moment, so later price changes never alter past sales. `unitCost` is hidden from Staff Users.
- **Tax and totals.** Selling prices are tax-exclusive. `app.sales.tax-rate` (default 0.15) is added on top: `tax = (subtotal - discount) x rate`, rounded half-up to 2 decimals, `total = subtotal - discount + tax`. The database also enforces `total = subtotal - discount + tax` and `line_total = quantity x unit_price`.
- **Receipt numbers** look like `MAIN-000123`: store code plus a per-store counter, unique within the enterprise.
- **Voids.** Voiding (administrators and managers) marks the sale VOIDED, keeps the record, and returns its stock as RETURN movements linked to the sale. A sale can be voided only once. Refunds of part of a sale are not built yet.
- **Back-dating.** `soldAt` defaults to now. Only administrators and managers may set it, and never in the future. Staff Users cannot.
- **CSV sales import.** `POST /api/imports/sales` (multipart: `file`, optional `affectStock`, default `false`). One row per sale line; rows with the same `sale_ref` form one sale.
  - Required columns: `sale_ref`, `sold_at`, `store_code`, `sku`, `quantity`. Optional: `unit_price`, `unit_cost` (historical prices; default to the product's current ones), `payment_method` (default OTHER).
  - `sold_at` accepts `2025-10-01T08:00:00Z`, `2025-10-01T08:00:00+02:00`, `2025-10-01T08:00:00` or `2025-10-01`. Values without an offset use `app.imports.default-zone` (Africa/Johannesburg).
  - Every sale is posted in its own transaction, so valid sales are saved and invalid ones are rejected as a whole and reported with row numbers (the header is row 1). A batch ends COMPLETED, PARTIAL or FAILED and is kept in `import_batches` with its errors.
  - Re-uploading a file cannot duplicate sales: each `sale_ref` can be imported once per enterprise.
  - `affectStock=false` records history only and leaves inventory untouched; voiding such a sale does not return stock. `affectStock=true` also posts SALE stock movements, and a sale without enough stock is rejected.
  - Imported sales get the current `app.sales.tax-rate`. Limits: 5 MB and 5000 rows per file.
- **Revenue is reported net and gross.** `netRevenue` = subtotal minus discounts (tax excluded). `taxCollected` = tax charged. `grossRevenue` = net + tax (what customers paid). `grossProfit` = net revenue minus cost of goods sold, and the margin is gross profit over net revenue. Only COMPLETED sales count, so voided sales never appear.
- **Time zones.** Days, weeks (Monday start) and months follow `app.analytics.zone` (default Africa/Johannesburg), so a sale at 23:30 UTC counts on the next local day. Trend buckets with no sales are returned with zeros so charts have no gaps. A trend may not exceed 1000 buckets.
- **Previous period.** `summary` also returns the period of equal length immediately before, with change percentages (null when the previous period had no revenue).
- **Product and category figures** use line totals: tax-exclusive and before sale-level discounts, because a discount applies to the whole sale and is not allocated to lines. Their totals can therefore exceed `netRevenue` when discounts were given.
- **Low-performing products** are active products that are in stock in the stores you can see, ranked worst first, including products that did not sell at all.
- **Analytics queries are plain SQL** (`NamedParameterJdbcTemplate`), always filtered by enterprise and by the caller's stores. If dashboards slow down at scale, add summary tables or materialised views behind the same endpoints.
- **Forecasting method.** `ForecastModel` is a weekday moving average: a day is forecast as the average of the same weekday over the previous 8 weeks, so Mondays are forecast from Mondays. The band comes from a back-test over the last 28 days: forecast plus or minus 1.2816 x the root-mean-square error, an 80% interval, never below zero. It needs at least 56 days (8 weeks) of sales and uses up to the last 84 days; today is excluded because it is unfinished. Forecast amounts are net revenue (tax excluded), like `netRevenue` in analytics. The model is plain Java with no dependencies, so a better model (for example Holt-Winters or a Python service) can replace it behind the same endpoints.
- **Forecast history is kept.** Every run stores new rows; readers see the latest run for each date, and `/api/forecasts/accuracy` compares past forecasts with real sales (MAPE, and how often the real figure fell inside the band). Days with no sales count as zero revenue, so a store that closes on Sundays is forecast near zero for Sundays.
- **Reports.** CSV has one row per sale of the period (voided sales included, with their status), times in the business time zone, a UTF-8 byte-order mark for Excel, and protection against spreadsheet formula injection; limit 50,000 rows. PDF is a management summary (summary against the previous period, stores, top 10 products, category contribution) built from the same numbers as the dashboard. Both respect store assignments exactly like analytics. The PDF uses the standard Helvetica font, so names with characters outside Western European alphabets may not render.
- **Sessions.** Access tokens last 15 minutes. Refresh tokens last 7 days, are random 256-bit secrets stored only as SHA-256 hashes, and are single use: each refresh issues a new pair. Presenting a refresh token that was already used is treated as theft and ends every session of that user (and is audited as TOKEN_REUSE_DETECTED). Access tokens carry the user's `token_version`; changing a password, an administrator resetting it, or deactivating the user raises the version, so older access tokens stop working immediately rather than at expiry.
- **Password reset.** `forgot-password` creates a 30-minute single-use token (a new request replaces the older one) and hands it to a `PasswordResetNotifier`. The default notifier only logs, and only when `app.security.log-reset-tokens=true` (dev profile). **Before going live, provide a `PasswordResetNotifier` bean that sends email** and mark it `@Primary`. The link points at `app.security.password-reset-url` (the frontend page that takes `?token=`).
- **Brute-force protection.** More than 5 failed logins for an email (or 30 for an IP) in 15 minutes returns 429 with `Retry-After`, even for the right password. Unknown emails are limited identically, so the limit cannot reveal which accounts exist, and unknown emails cost the same time as known ones. Password reset requests are limited the same way. The counters live in memory, so they are per application instance; use a shared store (for example Redis) if you run several instances.
- **Audit log.** `audit_logs` records who did what, when and from which IP: sign-ins (success, failure, blocked), logouts, password changes and resets, token reuse, enterprise, user, store, assignment, category and product changes (with before and after prices), stock adjustments, sale voids, imports, report exports and forecast generation. Entries never contain passwords or tokens. Business actions are audited inside their own transaction, so a rolled-back action leaves no entry; sign-ins and report exports are written independently. The table is append-only: a database trigger rejects every UPDATE and DELETE. Enterprise Administrators read their own enterprise's entries; Platform Administrators see platform events only, never tenant activity.
- **CORS.** Only the origins in `app.security.cors.allowed-origins` (`CORS_ALLOWED_ORIGINS`) may call the API from a browser; the default is none. No cookies are used, so credentials are not allowed. `Content-Disposition` and `Retry-After` are exposed so the frontend can name downloads and show retry times.
- **Production profile** (`SPRING_PROFILES_ACTIVE=prod`): Swagger UI and API docs are off, error responses carry no messages or stack traces, health details are hidden, liveness and readiness probes are on, shutdown is graceful.
- **Schema owned by Flyway.** Hibernate runs in `validate` mode. Add a new `V<n>__description.sql` per change; never edit an applied migration.
- **Deviations from the document:** `currency_code` is `VARCHAR(3)` with a CHECK instead of `CHAR(3)` (Hibernate schema validation friendliness), and currency cannot be changed after creation. `enterprises.status` (ACTIVE/SUSPENDED) is the proposed field from the revised document.

## Project layout

```
com.storeanalytics
├── config/      security chain, JWT and bootstrap properties, platform-admin bootstrap
├── security/    JwtService, JwtAuthenticationFilter, CurrentUser, TenantGuard
├── user/        AppUser, Role, account checks, user management (EA)
├── store/       stores, user-to-store assignments, StoreAccessService
├── catalog/     categories, products, search
├── inventory/   balances, stock movements, adjustments, low-stock filter
├── sales/       sales, sale items, atomic stock posting, voids
├── imports/     CSV parser, import batches, row-level error reports
├── audit/       append-only audit trail and its read endpoint
├── analytics/   dashboard queries: summary, trends, stores, products, categories, inventory
├── forecast/    weekday-average model, stored forecasts, accuracy check
├── reports/     CSV and PDF sales reports
├── enterprise/  entity, repository, service, controller, DTOs
├── auth/        login endpoint
└── common/      problem-detail error handling, paging, exceptions
```

## Next steps

10. React frontend: login with refresh handling, dashboards (Chart.js), sales, inventory and catalogue screens, import and report downloads, password reset pages.
11. Later: e-mail delivery for password reset, Redis-backed rate limiting if you run several instances, per-enterprise tax rate and time zone, partial refunds, supplier and purchase-order management, POS integration.
