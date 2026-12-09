# Test Cases and Results

Automated tests for the Smart Laundromat API, designed to verify functional requirements, input validation, security, and system reliability.

**Overall result:** 232 tests, 232 passed, 0 failures, 0 errors, 0 skipped.

**Build status:** SUCCESS

**Execution time:** 42.907 seconds (total Maven build time)

**Execution date:** December 8, 2026, 20:47:50 (UTC-0500)

## How the tests work

- The tests are in `backend/src/test/java/com/smartlaundromat`, organized by use case and Section 5 requirement. They use JUnit 5, Spring Boot's test support and MockMvc, which simulates HTTP requests to the API without starting an HTTP server.

- Most tests run inside a database transaction that is rolled back when the test ends. ConcurrencyTest and CAN-06 turn off the shared test transaction so the app's own transactions really commit or roll back, then delete the rows they created. Tests that sign in for real delete the sessions they create.

- Customers book the same way the page does: add a slot to the cart (`POST /api/cart/items`), then check out (`POST /api/cart/checkout`). Amounts include 13% HST, for example $5.00 + $0.65 for one washer block.

- The mocked Stripe payment gateway approves `pm_card_visa`, declines `pm_card_visa_chargeDeclined`, and accepts refunds, so the tests need no Stripe key or internet connection. The AI client is faked the same way, so no Gemini key is needed. The tests exercise application logic, security rules and SQL against PostgreSQL.

- Test environment: Java 21.0.1, Maven 3.10.1, PostgreSQL 15.17. GitHub Actions (`.github/workflows/ci.yml`) runs the same suite on Java 21 and PostgreSQL 15 for every pull request.

## Test Summary

| Requirement | Test Class | Tests | Passed | Failed |
|---|---|---:|---:|---:|
| UC1 – Customer Accounts | CustomerAccountsTest | 13 | 13 | 0 |
| UC2 – Search and Select a Machine | MachinesTest | 15 | 15 | 0 |
| UC3 – Reservations | ReservationsTest | 18 | 18 | 0 |
| UC4 – Payments | PaymentsTest | 14 | 14 | 0 |
| UC5 – Machine Status Simulation | MachineStatusTest | 20 | 20 | 0 |
| UC6 – Notifications | NotificationsTest | 6 | 6 | 0 |
| UC8 – Administration | AdminDashboardTest | 10 | 10 | 0 |
| UC8 – Account Status | AccountStatusTest | 6 | 6 | 0 |
| UC9 – Analytics | AnalyticsSummaryTest | 4 | 4 | 0 |
| UC10 – AI Machine Search | AiSearchTest | 10 | 10 | 0 |
| Cart, Checkout and Orders (Lecture 7) | CartCheckoutTest | 17 | 17 | 0 |
| Reservation Cancellation and States | ReservationCancelTest | 12 | 12 | 0 |
| Section 5.2 – Database Integrity | DatabaseIntegrityTest | 21 | 21 | 0 |
| Section 5.3 – Transactions and Concurrency | ConcurrencyTest | 8 | 8 | 0 |
| Sections 5.4–5.5 – Application Security | SecurityTest | 15 | 15 | 0 |
| Sections 5.4–5.5 – Sessions | SessionSecurityTest | 15 | 15 | 0 |
| Sections 5.4–5.5 – Production Session Cookie | SecureSessionCookieTest | 1 | 1 | 0 |
| Sections 5.4–5.5 – Login Rate Limiting | LoginThrottleTest | 5 | 5 | 0 |
| Sections 5.4–5.5 – Security Headers and Request IDs | SecurityHeadersTest | 3 | 3 | 0 |
| Section 7 – Performance, Reliability and Observability | ObservabilityTest | 11 | 11 | 0 |
| Section 7 – Live Updates (Server-Sent Events) | LiveUpdatesTest | 8 | 8 | 0 |
| **Total** | | **232** | **232** | **0** |

## Test cases

### UC1: Customer registration and sign-in

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| UC1-01 | Registering with valid details creates a customer account with a hashed password | Pass |
| UC1-02 | Registering with an email that is already used returns 409 | Pass |
| UC1-03 | Registering with a blank name, invalid email or short password returns 400 | Pass |
| UC1-04 | Signing in with the correct email and password starts a session with the customer role | Pass |
| UC1-05 | Signing in with a wrong password or unknown email returns 401 | Pass |
| UC1-13 | Registration without a CSRF token returns 403 | Pass |
| UC1-06 | Signing out ends the session | Pass |
| UC1-07 | Customer pages return 401 when nobody is signed in | Pass |
| UC1-08 | A signed-in customer can view their own reservations | Pass |
| UC1-09 | Customers can only view their own reservations | Pass |
| UC1-10 | Protected resources cannot be accessed after logout | Pass |
| UC1-11 | Registration enforces password length boundaries | Pass |
| UC1-12 | A newly registered customer can immediately sign in | Pass |

### UC2: Search and select a machine

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| UC2-01 | Browsing machines requires signing in: 401 when signed out, 200 when signed in | Pass |
| UC2-02 | The machine list shows each machine's name, type and status | Pass |
| UC2-03 | Filtering by type only returns machines of that type | Pass |
| UC2-04 | Filtering by availability hides machines that are out of service or deactivated | Pass |
| UC2-05 | Filtering by a type that doesn't exist returns 400 | Pass |
| UC2-06 | Selecting a machine returns its details, and a deactivated machine shows as unavailable | Pass |
| UC2-07 | Selecting a machine that doesn't exist returns 404 | Pass |
| UC2-08 | Filtering by type and availability returns only matching machines | Pass |
| UC2-09 | Availability filtering excludes all unavailable machine states | Pass |
| UC2-10 | Browsing without availability filtering displays all machine statuses | Pass |
| UC2-11 | Searching with no matching machines returns an empty list | Pass |
| UC2-12 | Machine type filtering ignores capitalization and surrounding spaces | Pass |
| UC2-13 | Missing or blank machine type returns all machine types | Pass |
| UC2-14 | Selecting an individual machine requires authentication | Pass |
| UC2-15 | Invalid query parameters and machine identifiers are rejected | Pass |

### UC3: Schedule and reserve a machine

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| UC3-01 | A valid one-hour reservation is confirmed and priced at two 30-minute blocks | Pass |
| UC3-02 | A reservation that starts in the past returns 400 | Pass |
| UC3-03 | A reservation can be made more than 14 days ahead | Pass |
| UC3-04 | A reservation whose length isn't a multiple of 30 minutes returns 400 | Pass |
| UC3-05 | A reservation can start at any minute (e.g. 10:10), as long as its length is in 30-minute blocks | Pass |
| UC3-06 | A reservation longer than four hours returns 400, and exactly four hours is allowed | Pass |
| UC3-07 | A reservation that ends before it starts, or is missing fields, returns 400 | Pass |
| UC3-08 | Booking a time that overlaps another reservation on the same machine returns 409 | Pass |
| UC3-09 | Booking right after another reservation ends, or the same time on another machine, is allowed | Pass |
| UC3-10 | Booking a machine that is out of service or deactivated returns 409 | Pass |
| UC3-11 | Booking a machine that doesn't exist returns 404 | Pass |
| UC3-12 | Only signed-in customers can reserve: 401 when signed out, 403 for admins | Pass |
| UC3-13 | Malformed reservation JSON returns 400 with problem details | Pass |
| UC3-14 | Booking an identical time slot returns 409 | Pass |
| UC3-15 | Booking that overlaps the beginning of a reservation returns 409 | Pass |
| UC3-16 | Booking completely inside an existing reservation returns 409 | Pass |
| UC3-17 | Booking that completely surrounds an existing reservation returns 409 | Pass |
| UC3-18 | Booking that ends exactly when another reservation starts is allowed | Pass |

### UC4: Payment

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| UC4-01 | A successful payment is recorded as SUCCEEDED with its amount and Stripe reference | Pass |
| UC4-02 | The price depends on the machine type: washers cost $5.00 and dryers $3.00 per block | Pass |
| UC4-03 | A declined card returns 402 and is recorded as FAILED | Pass |
| UC4-04 | After a declined card, the customer can retry and book the same time slot | Pass |
| UC4-05 | A declined reservation doesn't appear in the customer's reservations | Pass |
| UC4-06 | If Stripe can't be reached, the customer gets an error instead of a booking | Pass |
| UC4-07 | Customers only see their own reservations and payments | Pass |
| UC4-08 | Unsupported payment methods are rejected without charging the customer | Pass |
| UC4-09 | Missing or empty payment methods return 400 | Pass |
| UC4-10 | An overlapping reservation does not trigger another payment | Pass |
| UC4-11 | Invalid reservations do not trigger payment | Pass |
| UC4-12 | Stripe provider failure does not record a successful payment | Pass |
| UC4-13 | Failed and successful payment attempts are both recorded after retry | Pass |
| UC4-14 | Maximum-duration reservations have the correct payment amounts | Pass |

### UC5: Machine Status Simulation

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| UC5-01 | An admin can change an available machine to reserved | Pass |
| UC5-02 | An admin can change a reserved machine to in use | Pass |
| UC5-03 | An admin can return an in-use machine to available | Pass |
| UC5-04 | An admin can mark a machine as out of service | Pass |
| UC5-05 | An admin can restore an out-of-service machine | Pass |
| UC5-06 | Invalid statuses are rejected without changing the machine | Pass |
| UC5-07 | Customers cannot change machine status | Pass |
| UC5-08 | Signed-out users cannot change machine status | Pass |
| UC5-09 | A reserved machine cannot be booked | Pass |
| UC5-10 | An in-use machine cannot be booked | Pass |
| UC5-11 | An out-of-service machine cannot be booked | Pass |
| UC5-12 | Restoring available status allows reservations again | Pass |
| UC5-13 | Updating a nonexistent machine returns 404 | Pass |
| UC5-14 | Saving the same status repeatedly is allowed | Pass |
| UC5-15 | Missing and null statuses are rejected | Pass |
| UC5-16 | Manual status changes preserve existing confirmed reservations | Pass |
| UC5-17 | Changing one machine does not affect other machines | Pass |
| UC5-18 | Availability filtering reflects machine status changes | Pass |
| UC5-19 | Status updates require a CSRF token | Pass |
| UC5-20 | Dryer status changes are supported and persisted | Pass |

### UC6: Notifications

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| UC6-01 | A paid and confirmed reservation creates a confirmation notification | Pass |
| UC6-02 | A declined payment doesn't create a notification | Pass |
| UC6-03 | Customers only see their own notifications | Pass |
| UC6-04 | Notifications return 401 when signed out and 403 for admins | Pass |
| UC6-05 | Publishing a ReservationConfirmed event creates a confirmation notification | Pass |
| UC6-06 | A ReservationCancelled event creates a cancellation notification, mentioning a refund only if there was one | Pass |

### UC8: Administration

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| UC8-01 | The admin dashboard shows machines, reservations and payments | Pass |
| UC8-02 | Customers get 403 on admin pages, and signed-out users get 401 | Pass |
| UC8-03 | An admin can add a machine | Pass |
| UC8-04 | Adding a machine with a name that is already used returns 409 | Pass |
| UC8-05 | Adding a machine with a blank name, unknown type or unknown status returns 400 | Pass |
| UC8-06 | An admin can rename a machine and change its status | Pass |
| UC8-07 | Updating a machine that doesn't exist returns 404, and renaming to a used name returns 409 | Pass |
| UC8-08 | A deactivated machine can't be booked, and reactivating it makes it bookable again | Pass |
| UC8-09 | Deactivating a machine cancels and refunds its future reservations and notifies the customer | Pass |
| UC8-10 | Deactivating a machine keeps reservations that have already started | Pass |

### UC8: Account status

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| ACC-01 | The admin dashboard lists accounts with their role and status | Pass |
| ACC-02 | A disabled customer cannot sign in, and gets the same message as a wrong password | Pass |
| ACC-03 | Re-enabling the account lets the customer sign in again | Pass |
| ACC-04 | Disabling a signed-in customer ends their session on the next request | Pass |
| ACC-05 | Admin accounts and unknown ids cannot be disabled (404) | Pass |
| ACC-06 | Only admins can change account status, and only with a CSRF token | Pass |

### UC9: Analytics

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| UC9-01 | The summary counts machines, reservations and completed payments | Pass |
| UC9-02 | A declined payment isn't counted as a reservation or a completed payment | Pass |
| UC9-03 | With no data, every count is 0 | Pass |
| UC9-04 | Customers get 403 on the summary, and signed-out users get 401 | Pass |

### UC10: AI machine search

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| UC10-01 | AI search needs a signed-in customer: 401 when signed out, 403 for admins | Pass |
| UC10-02 | A valid AI answer returns only the matching machines and says what it understood | Pass |
| UC10-03 | The AI's answer is normalised: capital letters and spaces are tolerated | Pass |
| UC10-04 | Values the AI invents are ignored instead of being used | Pass |
| UC10-05 | Asking for unavailable machines returns busy, reserved, broken and deactivated machines | Pass |
| UC10-06 | Asking for both machine types that are free returns free washers and free dryers | Pass |
| UC10-07 | Asking for one specific status returns only machines with that status | Pass |
| UC10-08 | Asking for several statuses returns machines with any of them | Pass |
| UC10-09 | If the AI service is unavailable the customer gets 503 and the normal filters still work | Pass |
| UC10-10 | A blank or over-long query returns 400 without calling the AI | Pass |

### Cart, checkout and orders (lecture 7)

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| CART-01 | Adding slots returns the cart with server prices, 13% HST and the total | Pass |
| CART-02 | The cart is saved in the database for the customer, and each customer only sees their own | Pass |
| CART-03 | Checkout makes one order and one Stripe payment for the total, books every slot and empties the cart | Pass |
| CART-04 | A customer can remove their own cart items, but not another customer's (404) | Pass |
| CART-05 | The same slot is only added once; an overlapping slot on the same machine is refused | Pass |
| CART-06 | Adding checks the slot: bad times 400, unknown machine 404, unavailable or booked 409 | Pass |
| CART-07 | Checkout checks the cart again: a machine that went out of service stops it, and nothing is charged | Pass |
| CART-08 | If someone else books a slot first, checkout is refused and nothing is booked or charged | Pass |
| CART-09 | A declined card returns 402, saves the order as PAYMENT_FAILED and keeps the cart for a retry | Pass |
| CART-10 | Checking out an empty cart returns 409 and charges nothing | Pass |
| CART-11 | A cart holds at most 10 bookings | Pass |
| CART-12 | Cancelling one reservation of an order refunds only that reservation's share | Pass |
| CART-13 | Only signed-in customers can use the cart and orders, and changes need a CSRF token | Pass |
| CART-14 | The order keeps the price and tax charged for each reservation | Pass |
| CART-15 | Order state machine: PENDING_PAYMENT can become PAID or PAYMENT_FAILED, and those are final | Pass |
| CART-16 | Booking a slot again after cancelling it is charged again (new Stripe idempotency key) | Pass |
| CART-17 | Retrying the same cart with the same card reuses the key, so Stripe cannot charge twice | Pass |

### Reservation cancellation and states

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| CAN-01 | A customer cancels an upcoming paid reservation, is refunded and notified | Pass |
| CAN-02 | The cancelled time slot can be booked again | Pass |
| CAN-03 | Another customer's reservation looks not found and is left unchanged | Pass |
| CAN-04 | A cancelled reservation cannot be cancelled again or refunded twice | Pass |
| CAN-05 | A reservation that has already started cannot be cancelled | Pass |
| CAN-06 | If Stripe cannot refund, the whole cancel is rolled back and the answer is 502 | Pass |
| CAN-07 | Only customers can cancel, and only with a CSRF token | Pass |
| CAN-08 | The state machine only allows Confirmed -> Payment Failed or Cancelled | Pass |
| CAN-09 | A declined booking cannot be cancelled (Payment Failed is final) | Pass |
| CAN-10 | An admin cancels a customer's upcoming booking; it is refunded and the customer is notified | Pass |
| CAN-11 | Admins follow the same rules: no second cancel, no unknown id, customers cannot use it | Pass |
| CAN-12 | An admin cannot cancel a booking that has already started | Pass |

### Section 5.2: Database Integrity

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| DB-01 | Duplicate customer email is rejected | Pass |
| DB-02 | Invalid customer role is rejected | Pass |
| DB-03 | Duplicate machine name is rejected | Pass |
| DB-04 | Invalid machine type is rejected | Pass |
| DB-05 | Invalid machine status is rejected | Pass |
| DB-06 | Reservation requires an existing customer | Pass |
| DB-07 | Reservation requires an existing machine | Pass |
| DB-08 | Reservation cannot have a NULL machine ID | Pass |
| DB-09 | Invalid reservation status is rejected | Pass |
| DB-10 | Reservation end must be after its start | Pass |
| DB-11 | Database rejects overlapping confirmed reservations | Pass |
| DB-12 | Adjacent reservations are accepted | Pass |
| DB-13 | Payment requires an existing reservation | Pass |
| DB-14 | Negative payment amount is rejected | Pass |
| DB-15 | Invalid payment status is rejected | Pass |
| DB-16 | Duplicate successful payment is rejected | Pass |
| DB-17 | Notification requires an existing customer | Pass |
| DB-18 | Zero payment amount is rejected | Pass |
| DB-19 | Failed payment does not block another reservation | Pass |
| DB-20 | Cancelled reservation does not block another reservation | Pass |
| DB-21 | Equal reservation start and end times are rejected | Pass |

### Section 5.3: Transactions and Concurrency

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| TX-01 | Simultaneous identical bookings allow only one success | Pass |
| TX-02 | Simultaneous partially overlapping bookings are rejected | Pass |
| TX-03 | Concurrent bookings on different machines both succeed | Pass |
| TX-04 | Concurrent adjacent reservations both succeed | Pass |
| TX-05 | Duplicate simultaneous requests from one customer | Pass |
| TX-06 | Five customers compete for one reservation slot | Pass |
| TX-07 | Failed payment releases the reservation slot | Pass |
| TX-08 | Payment provider exception rolls back local transaction | Pass |

### Sections 5.4 and 5.5: Application Security

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| SEC-01 | Registration cannot assign the ADMIN role | Pass |
| SEC-02 | SQL injection cannot bypass authentication | Pass |
| SEC-03 | SQL injection in machine filters is rejected | Pass |
| SEC-04 | SQL-like registration input is stored as data | Pass |
| SEC-05 | Excessively long customer name is rejected | Pass |
| SEC-06 | Customer cannot deactivate a machine | Pass |
| SEC-07 | Administrator cannot access customer reservations | Pass |
| SEC-08 | Administrator cannot access customer notifications | Pass |
| SEC-09 | Administrator cannot create customer reservations | Pass |
| SEC-10 | Session response does not expose password information | Pass |
| SEC-11 | Admin dashboard does not expose password hashes | Pass |
| SEC-12 | Validation errors do not expose rejected passwords | Pass |
| SEC-13 | Malformed requests do not expose internal stack traces | Pass |
| SEC-14 | Protected endpoints reject unauthenticated requests | Pass |
| SEC-15 | Admin machine updates require a CSRF token | Pass |

### Sections 5.4 and 5.5: Sessions

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| SESS-01 | The session cookie is HttpOnly, SameSite=Lax, host-only and path / | Pass |
| SESS-02 | The session id is a random UUID and the session is stored in PostgreSQL | Pass |
| SESS-03 | Sessions expire after 30 minutes without activity | Pass |
| SESS-04 | A valid session keeps the user signed in across page loads | Pass |
| SESS-05 | Signing in issues a new session id, so a fixed id stops working | Pass |
| SESS-06 | Signing out deletes the server-side session and clears the cookie | Pass |
| SESS-07 | An expired session is rejected with a session-expired message | Pass |
| SESS-08 | A made-up session id is rejected | Pass |
| SESS-09 | A request with no session gets the normal sign-in message | Pass |
| SESS-10 | Expired sessions are deleted from PostgreSQL by the cleanup job | Pass |
| SESS-11 | Session ids are never put in URLs or response bodies | Pass |
| SESS-13 | A customer's session stays valid while the account is unchanged | Pass |
| SESS-14 | Demoting an admin ends their session, so admin pages are refused at once | Pass |
| SESS-15 | Promoting a customer ends their session, so they sign in again to get the new role | Pass |
| SESS-16 | Removing an account ends its session | Pass |

### Sections 5.4 and 5.5: Session cookie in production

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| SESS-12 | With SESSION_COOKIE_SECURE=true the cookie is Secure and uses the __Host- prefix | Pass |

### Sections 5.4 and 5.5: Login rate limiting

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| RATE-01 | After 5 failed attempts, even the right password gets 429 with Retry-After | Pass |
| RATE-02 | Fewer than 5 failures still allow sign-in, and success clears the count | Pass |
| RATE-03 | Emails are matched without case or spaces, so the limit cannot be dodged | Pass |
| RATE-04 | One IP address trying many emails is blocked after 20 failures | Pass |
| RATE-05 | Unknown emails are limited the same way, so 429 does not reveal accounts | Pass |

### Sections 5.4 and 5.5: Security headers and request IDs

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| HDR-01 | The page and the API send a Content-Security-Policy that blocks inline and outside scripts | Pass |
| HDR-02 | Every API response carries a new random X-Request-Id | Pass |
| HDR-03 | A safe X-Request-Id from the caller is kept; an unsafe one is replaced | Pass |

### Section 7: Performance, Reliability and Observability

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| OBS-01 | The health endpoint reports the service as UP without signing in | Pass |
| OBS-02 | The health endpoint hides component details from anonymous callers | Pass |
| OBS-03 | An admin sees the database component in the health report | Pass |
| OBS-04 | Each API call is logged with its method, path, status and duration | Pass |
| OBS-05 | A request rejected by security is logged with its 401 status | Pass |
| OBS-06 | A paid order is logged with its id, customer id, number of reservations and amount | Pass |
| OBS-07 | A declined payment is logged as a warning | Pass |
| OBS-08 | Logs identify a customer by database id and never by email address | Pass |
| OBS-09 | A failing payment provider returns 502 and is logged as an error | Pass |
| OBS-10 | An unknown API path returns 404 instead of a server error | Pass |
| OBS-11 | The connection pool is bounded and gives up rather than queueing forever | Pass |

### Section 7: Live updates (Server-Sent Events)

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| LIVE-01 | Only signed-in users can open a live connection | Pass |
| LIVE-02 | A signed-in customer or admin gets an event stream that starts with "ready" | Pass |
| LIVE-03 | When an admin changes a machine, open customer pages are told at once, without a refresh | Pass |
| LIVE-04 | A new or cancelled booking is pushed as "bookings" | Pass |
| LIVE-05 | A change that is rolled back is never announced | Pass |
| LIVE-06 | Messages only say what kind of thing changed, never any data | Pass |
| LIVE-07 | A change made on another app instance reaches pages on this one (PostgreSQL NOTIFY) | Pass |
| LIVE-08 | Anything but a plain change word on the channel is ignored | Pass |

## Differences from the Milestone 1 design document

Three tests check behaviour that differs from what the Milestone 1 design document described. The application's behaviour is the intended one, and the design document will be updated to match.

| ID | Design document | Application |
|---|---|---|
| UC2-01 | Browsing machines is public | Customers sign in before browsing machines |
| UC3-03 | Machines are bookable up to 14 days ahead | There is no limit on how far ahead a machine can be booked |
| UC3-05 | Reservations are aligned to 30-minute blocks | A reservation can start at any minute; its length must be in 30-minute blocks |

## Testing limitations

- Payment gateway responses are mocked; live Stripe sandbox transactions, including a cart checkout and a partial refund of one booking, are not verified by this suite.

- Reservation overlap coverage includes sequential requests and concurrent MockMvc requests using independent transactions. This is not a production load test; simultaneous administrator deactivation during checkout is not covered.

- Machine status changes are manual; the suite verifies reservation preservation but does not verify physical usage against reservation schedules.

- The page (cart tab, checkout form, My Bookings) was checked by hand in a browser, not by automated tests. Browser-based end-to-end testing, XSS rendering and AI-specific security verification are outside the scope of this suite. Log assertions check the lines the application writes, not log collection or retention in a deployed environment, and the suite does not load-test the connection pool or measure response times under contention. Local rollback tests do not establish atomicity across Stripe and PostgreSQL.

- AI responses are mocked; live Gemini calls, the fallback between models, and the quality of the AI's interpretation are checked manually, not by this suite.

## Running the tests

1. Start the database the same way as for the app (`docker compose up -d db`), or point the tests at another PostgreSQL database with `DB_URL`, `DB_USER` and `DB_PASSWORD`.

2. From the `backend` folder, run the full test suite:
   ```sh
   mvn test
   ```

3. To run the tests for a specific use case, specify its test class. For example, to run UC1:
   ```sh
   mvn -Dtest=CustomerAccountsTest test
   ```

4. To run an individual test method, specify the class and method name:
   ```sh
   mvn -Dtest=CustomerAccountsTest#customerCanViewOwnReservations test
   ```

Maven prints a pass/fail count for each test class. Detailed reports are written to `backend/target/surefire-reports`.
