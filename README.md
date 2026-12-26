# Tomato Live

Order dispatch and live tracking backend. Java 21+, Spring Boot 4.1, PostgreSQL, Redis.

## Run locally

```powershell
docker compose up -d
$env:EVAL_ENABLED="true"
.\mvnw spring-boot:run
```

- API docs: http://localhost:8080/docs
- Tests (database and Redis running): `.\mvnw test`
- Load simulator (app running, second terminal): `java simulator/Simulator.java`

## API

| Method and path | Who |
| --- | --- |
| POST /api/auth/register, /api/auth/login | anyone |
| POST /api/orders (header Idempotency-Key) | customer |
| POST /api/orders/{id}/status | restaurant, rider, customer (cancel), admin |
| GET /api/orders/{id} | people involved in the order |
| GET /api/orders/{id}/track | SSE |
| POST /api/riders/{id}/location | that rider |
| GET /api/riders/{id}/offers | that rider |
| POST /api/riders/{id}/offers/{offerId}/accept | that rider |
| POST /api/payments/webhook | signed, no token |
| POST /api/support/ask | customer, admin |
| GET /api/admin/delays | admin |
| POST /api/eval/actors, /api/eval/pay/{orderId} | only with EVAL_ENABLED=true |

Errors look like `{"error":{"code":"...","message":"..."}}`.

### Bodies

```json
register: {"email":"a@b.com","password":"secret123","role":"RESTAURANT","lat":12.97,"lng":77.59}
order:    {"restaurant_id":2,"items":[{"name":"dosa","qty":2,"price":60}],"delivery":{"lat":12.98,"lng":77.60}}
status:   {"status":"ACCEPTED"}
location: {"lat":12.97,"lng":77.59}
support:  {"question":"where is my order?","order_id":1}
```

### Tracking events (SSE)

`snapshot` on connect, then `status`, `location` and `eta` (also every 15 s). Send the Bearer token,
or `?access_token=` from a browser EventSource.

## Design

- **State machine:** PLACED, ACCEPTED, READY, PICKED_UP, DELIVERED. Accepting needs a successful payment.
  A customer can cancel while PLACED; restaurant or admin until pickup.
- **Queue:** the `jobs` table, read with `FOR UPDATE SKIP LOCKED`. A job is written in the same
  transaction as the order change, so it cannot be lost between two systems.
- **No double assignment:** unique indexes allow one pending and one accepted offer per order.
- **Capacity:** reserved when the offer is made (`load < capacity`), backed by a CHECK constraint.
- **Locations:** Redis GEO plus a last-seen sorted set; silent for 60 s means offline.
- **AI:** the model must call `get_order`. Delay reasons come from rules in code. Without AI_API_KEY,
  or if the call fails, the answer is built from those rules.

## Known limits

- One app instance: SSE subscribers and rate limits are held in memory.
- ETA uses straight-line distance x 1.3 at 20 km/h.
- No refunds. A rider who goes offline after accepting is not reassigned automatically.
