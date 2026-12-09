# Smart Laundromat

A laundromat portal built with HTML, CSS, and JavaScript, with a Spring Boot API and a PostgreSQL database. Customers can book machines and view their reservations. Administrators manage machines and review reservations and payments.

## Run locally

Use Java 17 or later, Maven, and PostgreSQL. If you use Docker for PostgreSQL, open Docker Desktop before starting.

1. Start PostgreSQL from the project root.

   ```sh
   docker compose up -d db
   ```

   If you already have PostgreSQL, create a database and pass its connection settings to Spring Boot with `DB_URL`, `DB_USER`, and `DB_PASSWORD`. The Compose database and Spring Boot defaults match.

2. Start Spring Boot and leave it running.

   ```sh
   cd backend
   mvn spring-boot:run
   ```

3. Open [localhost:8080](http://localhost:8080). Spring Boot serves both the frontend and the API.

After saving edits to HTML, CSS, or JavaScript, refresh the browser to see them. Restart Spring Boot after editing Java code or application settings.

## Try the reservations page

A fresh account shows an empty list. Sign in, select an available machine, then choose a date, start time, and duration, and select **Add to cart**. The **Cart** tab at the top shows how many slots are in your cart. Reservations cover one to eight consecutive 30-minute blocks, up to four hours. Add as many slots as you like (up to 10), then open the **Cart** tab and check out once. The order and its bookings appear under My Bookings.

Try adding an overlapping time on the same machine. The form reports that the machine is already reserved for that time. You can book the same time on another available machine or book the original machine starting when the first reservation ends.

If an existing database already has overlapping confirmed reservations for a machine, resolve those conflicts before starting the updated app. PostgreSQL validates existing reservations when it installs the constraint.

## Try a simulated payment

Copy a secret key from your [Stripe sandbox API keys](https://dashboard.stripe.com/apikeys) into the `STRIPE_TEST_SECRET_KEY` environment variable before starting Spring Boot. Use an `sk_test_` key or an `rk_test_` key with Customers and PaymentIntents write access.

Add one or more slots to your cart, then open the **Cart** tab and enter made-up values in the four test payment fields. Each 30-minute washer block costs $5.00 CAD and each dryer block costs $3.00 CAD, before 13% HST. Select **Check out** to take one test payment for the whole cart and book every slot.

To test a decline, select **Simulate a declined payment** before checking out. The app records the failed attempt without booking anything and keeps your cart. Clear the option and check out again. The database records each reservation's share of the amount and the outcome.

The server creates and confirms a [Stripe PaymentIntent](https://docs.stripe.com/api/payment_intents/create) using a [test PaymentMethod](https://docs.stripe.com/testing). The sandbox transaction is linked to a Stripe Customer with the name and email from registration. The values entered in the payment fields stay in the browser. The app saves the Stripe PaymentIntent ID with the local payment when Stripe provides one.

## Try notifications

Notifications are messages stored in the app, in the `notifications` table. After a successful payment, the server saves a "Reservation confirmed" message for that customer, and it appears in the **Notifications** list on the customer dashboard (newest first, up to 20) without refreshing. Declined payments do not create a notification. Admin accounts do not have a Notifications section. Customers can only view their own notifications.

Notifications are created through Spring events. After a successful checkout, `OrderService` publishes a `ReservationConfirmed` event for each booking. When an admin deactivates a machine, `AdminService` publishes a `ReservationCancelled` event for each cancelled reservation. `NotificationListener` hears each event and saves the notification in the same database transaction, so a notification exists only if its booking or cancellation was saved.

## Sign-in sessions

Sign-in is session based. Spring Session stores each session in PostgreSQL (`spring_session` tables), and the browser only holds a random session id in the `SESSION` cookie. The page never reads or stores that id, and it is never put in a URL or written to the logs.

- The cookie is `HttpOnly`, `SameSite=Lax`, `Path=/` and host-only. Set `SESSION_COOKIE_SECURE=true` when the app is served over HTTPS so the cookie is only sent over HTTPS and is named `__Host-SESSION` (the browser then refuses any copy that is not Secure, host-only and `Path=/`). It is off by default so `http://localhost` keeps working with the plain `SESSION` name.
- A new session id is issued at sign-in, so an id set before sign-in cannot be reused (session fixation).
- Sessions end after 30 minutes without a request. An expired or unknown session id gets a 401 with `"code": "SESSION_EXPIRED"`, and the page goes back to sign-in with a message.
- Signing out deletes the session from PostgreSQL and tells the browser to delete the cookie.
- On every request the server checks the signed-in account in the database. If the account was removed or its role changed (for example an admin demoted to customer), the old session is deleted at once and the user must sign in again, so old access never lingers.
- Expired sessions are deleted from PostgreSQL every 5 minutes.

## Security and operations

- **Sign-in rate limiting:** after 5 failed sign-ins for one email, or 20 from one IP address, within 15 minutes, `POST /api/login` answers `429 Too Many Requests` with a `Retry-After` header until the 15 minutes pass. Failures are stored in PostgreSQL (`login_failures`), so every app instance sees the same counts. The answer is the same whether or not the account exists.
- **Content-Security-Policy:** every response tells the browser to run scripts and styles only from this site, so injected inline scripts do not run, and other sites cannot frame the page.
- **Request ids:** every API response has an `X-Request-Id` header, and every log line written during that request shows the same id, so all the lines for one request can be found together.
- **Continuous integration:** `.github/workflows/ci.yml` builds the backend and runs every test against PostgreSQL on each push to `main` and each pull request.

## Live updates

Open pages update by themselves when the server's data changes, so nobody has to refresh the browser. The server starts the update, using Server-Sent Events (SSE):

- After sign-in, the page opens one connection to `GET /api/events` and keeps it open.
- When an admin adds, changes, deactivates or reactivates a machine, the server sends a `machines` message down every open connection. A new or cancelled booking sends `bookings`.
- The message only says what kind of thing changed. The page then fetches the new data through the normal API, where the usual sign-in and role checks apply, so a message never shows anyone data they are not allowed to see.
- Messages are sent only after the database transaction commits, so a page never shows a change that was rolled back.
- What updates: a customer's machine list and cart, and an admin's summary, reservations, payments and accounts tables. If the machine a customer is booking goes out of service, its form closes with a message. An admin's machine cards are not redrawn, so unsaved edits are never lost.
- Several app instances: each instance only holds its own open connections, so the message is passed through PostgreSQL (`LISTEN`/`NOTIFY` on the `live_updates` channel, see `ChangeChannel`). The instance that made the change sends `NOTIFY`, and every instance, itself included, tells its own pages. So a customer connected to one instance sees a change an admin made on another. Only short words such as `machines` are passed on; anything else on the channel is ignored.
- Safety net: if the connection drops, the browser reconnects by itself and the page catches up. The page also checks once a minute while visible, and whenever the tab comes back into view.

The server still checks everything on every request, so even a page that has not updated yet cannot book an unavailable machine or keep access that was taken away.

## Account status

Admins see every account in the **Accounts** table on the admin dashboard and can **Disable** or **Enable** a customer (`POST /api/admin/customers/{id}/disable` or `/enable`). A disabled customer cannot sign in (they get the same "email or password is incorrect" message, so the account is not revealed), and any session they already have ends on their next request. Their reservations are kept. Admin accounts cannot be disabled, so an admin cannot lock everyone out.

## Design decisions

These topics came up in the course but were left out on purpose:

- **Password reset, email verification and multi-factor sign-in:** each one needs a real email or SMS service to send codes or links. Faking them would look secure without being secure, so they are future work. Account status (above) and sign-in rate limiting cover the risks we can handle without that service.
- **Plain JavaScript instead of React:** the page is small (one HTML file, one script), so React would add a build step and a framework without much gain. It still follows the ideas from the React lectures: the page keeps its own state, redraws parts of the page from that state, reacts to events, and talks to the server only through the REST API with `fetch`. Page text is always set with `textContent`, so data from the server can never run as script.
- **No circuit breaker, metrics dashboard or caching:** these matter for a large system with heavy traffic. At our size, the simpler versions are enough: every Stripe and Gemini call has a timeout, a failed Stripe call rolls the whole transaction back and answers 502, Gemini falls back to backup models, `/actuator/health` reports when the database is down, and every log line carries a request id. Machine lists are one small query, so caching them would add the risk of showing stale availability without a real speed-up.
- **Registration says when an email is taken (409):** hiding this properly means sending a "check your email" message to every new sign-up, which again needs email. Sign-in itself never reveals whether an account exists, and rate limiting slows down anyone trying many emails.

## Cart, checkout and orders

Booking follows the cart, checkout and order design from lecture 7:

- **Cart:** each customer has one cart, saved in PostgreSQL (`carts` and `cart_items`), so it survives signing out and works on any device. A cart item is one machine for one time slot. The cart stores no prices: they are worked out on the server from the current rates every time, so the browser can never change a price. Adding a slot checks it straight away (valid times, machine available, slot not booked, no overlap with another slot in the cart).
- **Checkout:** `POST /api/cart/checkout` checks the whole cart again, because a machine may have gone out of service or a slot may have been taken since it was added. If anything is wrong, the answer is 409 naming the item to remove, and nothing is charged. Otherwise, in one transaction, it creates an order, books every slot, and takes **one** Stripe payment for the total.
- **Tax:** 13% Ontario HST is added to each booking's price, worked out with `BigDecimal` and rounded to the cent. The cart and the order show the subtotal, HST and total.
- **Orders:** an order (`orders` table, number like `SL-000042`) keeps the price and tax charged for each booking, so later rate changes do not change it. Each reservation is one line of its order. An order starts as `PENDING_PAYMENT` and becomes `PAID` or `PAYMENT_FAILED` (`Order.Status`). A declined card saves the order as `PAYMENT_FAILED` and keeps the cart so the customer can try another card. **My Bookings** groups the customer's reservations by order, showing each order's number, date, subtotal, HST and total (`GET /api/orders` with `GET /api/reservations`).
- **Refunds:** each reservation records its share of the order's payment. Cancelling one booking refunds only that share through Stripe; the rest of the order stays paid.

| Method | Path | What it does |
|---|---|---|
| GET | `/api/cart` | The cart with prices, HST and total |
| POST | `/api/cart/items` | Adds a machine and time slot (201) |
| DELETE | `/api/cart/items/{id}` | Removes one item |
| DELETE | `/api/cart` | Empties the cart (204) |
| POST | `/api/cart/checkout` | Pays and books everything (201, 402 declined, 409 item unavailable) |
| GET | `/api/orders` | The customer's paid orders |

There is no quantity, because one time slot on one machine can only be booked once.

## Cancelling a reservation

A customer can cancel their own upcoming reservation with **Cancel reservation** (`POST /api/reservations/{id}/cancel`). A paid booking is refunded through Stripe (its share of the order, including HST), the time slot becomes free, and a notification is saved. It all happens in one transaction: if Stripe cannot refund, nothing changes (502). Another customer's reservation answers 404, and one that has started, was cancelled or had its payment declined answers 409.

An admin can also cancel a customer's upcoming booking with **Cancel and refund** in the admin Reservations table (`POST /api/admin/reservations/{id}/cancel`), for example when the customer phones in. The same rules apply: only a confirmed booking that has not started, refunded through Stripe in one transaction, and the customer is notified that it was cancelled by the laundromat.

Reservations follow a small state machine (`Reservation.Status`): `Confirmed` can move to `Payment Failed` (card declined while booking) or `Cancelled` (by the customer, by an admin, or by an admin deactivating the machine). `Payment Failed` and `Cancelled` are final. Payments move only from `SUCCEEDED` to `REFUNDED`.

## Try AI machine search

Customers can describe the machine they want in plain English, such as "a free dryer", in the box above the machine list and select **Search with AI**. The server sends only that sentence to Google's Gemini API, which turns it into two search filters: machine type and one or more machine statuses (available, reserved, in use, out of service, or unavailable). The server checks those filters, ignores anything it does not recognise, and runs the same read-only machine search as the dropdown filters, so the AI never touches the database. The page shows what the AI understood.

To try it, create a key in [Google AI Studio](https://aistudio.google.com) and set the `GEMINI_API_KEY` environment variable before starting Spring Boot, in the same way as the Stripe key. `GEMINI_MODEL` selects the model (default `gemini-3.5-flash`). If that model is busy, broken or fails, the server tries the backups in GEMINI_FALLBACK_MODELS in order (default gemini-3.1-flash-lite,gemini-flash-lite-latest, gemini-3.6-flash), giving up after about 15 seconds. Without a key, or if Gemini is unavailable, `POST /api/ai/search` returns 503 with a message, and the dropdown filters keep working. The endpoint needs a signed-in customer, and a blank query or one over 300 characters returns 400. The query text and the key are never written to the logs.

## Try the admin role

Both roles use the same sign-in form. Public registration creates a Customer account. To try the Admin dashboard, register a separate account and run this in your local PostgreSQL client. Replace the example email with that account’s email in lowercase.

```sql
UPDATE customers
SET role = 'ADMIN'
WHERE email = 'admin@example.com';
```

Sign in with that account to open the Admin dashboard. If it was already signed in, sign out and back in to load the new role.

Select **Add Machine** at the top of **Manage machines** to open a form at the end of the machine list. Enter a name, choose a type and status, then select **Add machine** on the card. To edit an existing machine, change its details and select **Save changes**. Deactivated machines stay visible to customers as **Unavailable**, with booking disabled, and the machine remains marked **Inactive** in the dashboard. Deactivating a machine cancels its confirmed reservations that haven't started yet, refunds their Stripe test payments, and sends each customer a notification. Reservations already in progress or in the past are kept. If Stripe can't complete a refund, the machine stays active and nothing is cancelled, so you can try again.

Select **Reactivate machine** on an inactive machine to restore its saved status in the customer list. Customers can book it when that status is **Available**.

The **Reservations** table shows customers, scheduled times, and reservation statuses. The **Payments** table shows each recorded attempt with its reservation ID, amount, currency, outcome, and timestamp. Reload the dashboard to see new activity.

## Try the analytics summary

Sign in as an Admin. The **Summary** at the top of the dashboard shows the number of machines, reservations, and completed payments. Declined checkouts are not counted as reservations. With no data, each count shows 0. Adding a machine updates the summary, and reloading the dashboard picks up new reservations and payments. The summary is also available as JSON from `GET /api/admin/summary`, which returns 403 for customer accounts.

## Try the health endpoint

`GET /actuator/health` reports whether the application is running and can reach its database. It needs no sign-in, so a container platform or load balancer can poll it.

```sh
curl http://localhost:8080/actuator/health
```

A healthy service answers `{"status":"UP"}`. Stop PostgreSQL and call it again: the status changes to `DOWN` and the response code becomes 503. Component details, including the database, are shown only to a signed-in Admin, so the public response never describes the inside of the system. Under Docker Compose the backend container runs this check itself, so `docker compose ps` reports the API as healthy or unhealthy.

## Run the tests

The automated tests are in `backend/src/test`. With the database running, run them from the `backend` folder:

```sh
mvn test
```

Each test rolls back its changes, so your data is unchanged afterwards. Stripe and the AI service are faked, so no keys are needed. See [TEST_RESULTS.md](TEST_RESULTS.md) for every test case and the latest results.

## How it works

### Architecture

Smart Laundromat is a modular monolith. One Spring Boot application serves the browser UI and REST API, with PostgreSQL for persistence, Stripe's sandbox for payments, and Google's Gemini API for AI machine search. A single deployment keeps the browser and API on the same origin for session authentication. It also lets checkout, admin cancellation, and notifications coordinate their local database writes in Spring-managed transactions.

| Layer | Responsibility |
| --- | --- |
| Presentation | **Browser UI (view).** Spring Boot serves `index.html`, `styles.css`, and `app.js` from `backend/src/main/resources/static`. HTML structures the page, CSS styles it, and JavaScript handles interactions and calls the API. **Server-side presentation.** Controllers in `com.smartlaundromat.presentation` handle HTTP requests and responses. Spring Security manages sessions, role checks, and CSRF protection. |
| Business logic | Services in `com.smartlaundromat.business` handle registration, machine search, checkout, admin actions, notification retrieval, and AI machine search. Checkout validates and prices bookings, and admin deactivation coordinates cancellations and refunds. Application services define the transaction boundaries. |
| Data access and persistence | Repositories in `com.smartlaundromat.dataaccess` contain the SQL and map PostgreSQL rows to Java records. `schema.sql` defines tables and constraints, including the rule against overlapping confirmed bookings. The repositories also implement the row locks used during checkout. |
| External service communication | `StripePayments` in `com.smartlaundromat.externalservices` implements the `PaymentGateway` interface. It owns the HTTP requests, Stripe authentication, and interpretation of provider responses for customer creation, charges, and refunds. `GeminiClient` in `com.smartlaundromat.externalservices` implements the `AiClient` interface for the AI machine search. |

For example, when a customer books a machine, the reservation controller passes the request and the signed-in email to `ReservationService`. The service validates and prices the booking, claims the slot through a repository, and calls `PaymentGateway`. It records the payment outcome and publishes a ReservationConfirmed event on success, which NotificationListener turns into a notification. The controller turns the outcome into an HTTP response.

### Access and data

- Spring Security uses PBKDF2 password hashes and loads the saved role at sign-in. The browser sends the session cookie with each request. Signing out ends the session.
- The admin dashboard and machine management endpoints require the Admin role. Customer reservation and notification endpoints require the Customer role and use the signed-in email to scope the results.
- A reservation and its notifications are linked to the customer through `customer_id`. Checkout saves the confirmation notification in the same PostgreSQL transaction as the reservation and payment record.

### Performance, reliability and observability

Checkout is the busiest path, so the design keeps its critical section short and lets PostgreSQL arbitrate. A booking runs in one transaction that locks only the customer's row and the machine's row, so bookings for different machines proceed in parallel. Overlapping bookings are rejected by the `reservations_no_overlap` exclusion constraint rather than by application locking, which means the second request fails with 409 instead of waiting. Indexes cover the queries the pages actually run: reservations by customer and start time, machines by type and status, notifications by customer and creation time, and payments by reservation. The admin dashboard reads in a read-only transaction, so reporting never blocks a booking.

The connection pool is capped at 20 connections with a 10-second timeout, so a request waits at most 10 seconds for a free connection instead of waiting indefinitely. Stripe calls use a 3-second connect timeout and an 8-second read timeout. One bottleneck is accepted deliberately: the Stripe call happens inside the booking transaction, so a slow payment holds that machine's row lock until it returns. This keeps the reservation, payment record and notification in one atomic unit, which matters more at this scale than the lock held; moving payment outside the transaction would need a pending reservation state and a release job.

Retrying is safe. Each Stripe request carries an idempotency key derived from the checkout's cart items, so a retry after a timeout does not charge twice. Booking the same slot again after cancelling it makes new cart items and so a new key, so it is charged again rather than Stripe replaying the old, refunded payment. A unique index allows at most one successful payment per reservation. Schema constraints reject bad data even if application code has a bug.

For diagnosis, every API call is logged with its method, path, status and duration, . Checkout logs the confirmed reservation, declined payments and failing Stripe calls. Logs identify a customer by database id, never by email address, and request bodies and query strings are never logged, so passwords and payment fields stay out of them. Errors reach the client as one consistent `ProblemDetail` JSON shape with an appropriate status: 400 for invalid input, 401 when signed out, 403 without permission, 404 when missing, 409 for a conflict, 402 for a declined card, 502 when Stripe fails and 503 when no Stripe key is configured. An unexpected failure is logged with its stack trace and answered with a generic 500, so nothing internal leaks to the browser.

