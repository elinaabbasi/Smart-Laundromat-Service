# Test Cases and Results

Automated tests for the Smart Laundromat API, designed to verify functional requirements, input validation, security, and system reliability.

**Overall result:** 165 tests, 165 passed, 0 failures, 0 errors, 0 skipped.

**Build status:** SUCCESS

**Execution time:** 21.254 seconds (total Maven build time)

**Execution date:** November 29, 2026, 18:16:26 (UTC−05:00)

## How the tests work

- The tests are in `backend/src/test/java/com/smartlaundromat`, organized by use case and Section 5 requirement. They use JUnit 5, Spring Boot's test support and MockMvc, which simulates HTTP requests to the API without starting an HTTP server.

- Most tests run inside a database transaction that is rolled back when the test ends. ConcurrencyTest disables the shared test transaction, uses committed fixtures and independent request transactions, and explicitly cleans up its test records.

- The mocked Stripe payment gateway approves `pm_card_visa`, declines `pm_card_visa_chargeDeclined`, and accepts refunds, so the tests need no Stripe key or internet connection. The AI client is faked the same way, so no Gemini key is needed. The tests exercise application logic, security rules and SQL against PostgreSQL.

- Test environment: Java 25.0.2, Maven 3.10.1, PostgreSQL 19.0.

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
| UC9 – Analytics | AnalyticsSummaryTest | 4 | 4 | 0 |
| UC10 – AI Machine Search | AiSearchTest | 10 | 10 | 0 |
| Section 5.2 – Database Integrity | DatabaseIntegrityTest | 21 | 21 | 0 |
| Section 5.3 – Transactions and Concurrency | ConcurrencyTest | 8 | 8 | 0 |
| Sections 5.4–5.5 – Application Security | SecurityTest | 15 | 15 | 0 |
| Section 7 – Performance, Reliability and Observability | ObservabilityTest | 11 | 11 | 0 |
| **Total** | | **165** | **165** | **0** |

## Test cases

### UC1: Customer registration and sign-in

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| UC1-01 | Registering with valid details creates a customer account with a hashed password | Pass |
| UC1-02 | Registering with an email that is already used returns 409 | Pass |
| UC1-03 | Registering with a blank name, invalid email or short password returns 400 | Pass |
| UC1-04 | Signing in with the correct email and password starts a session with the customer role | Pass |
| UC1-05 | Signing in with a wrong password or unknown email returns 401 | Pass |
| UC1-06 | Signing out ends the session | Pass |
| UC1-07 | Customer pages return 401 when nobody is signed in | Pass |
| UC1-08 | A signed-in customer can view their own confirmed reservations | Pass |
| UC1-09 | Customers can only view their own reservations and cannot see another customer's reservations | Pass |
| UC1-10 | Accessing protected pages after signing out returns 401 | Pass |
| UC1-11 | Passwords between 8 and 128 characters are accepted, while passwords outside these boundaries return 400 | Pass |
| UC1-12 | A newly registered customer can sign in immediately and access their empty reservation list | Pass |
| UC1-13 | Registering without a CSRF token returns 403 | Pass |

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
| UC2-08 | Combined type and availability filtering: only available machines of the requested type are returned | Pass |
| UC2-09 | Availability filtering across all machine statuses: reserved, in-use, out-of-service and deactivated machines are excluded | Pass |
| UC2-10 | Display all machine statuses without availability filtering: all machines are returned with their correct statuses, including deactivated machines as UNAVAILABLE | Pass |
| UC2-11 | No machines match the search criteria: returns 200 OK with an empty array | Pass |
| UC2-12 | Case-insensitive and whitespace-tolerant type filtering: machine type is correctly normalized before filtering | Pass |
| UC2-13 | Missing, empty or blank machine type filter: machines of all types are returned | Pass |
| UC2-14 | Authentication required for individual machine selection: unauthenticated request returns 401; authenticated request returns machine details | Pass |
| UC2-15 | Invalid query parameters and machine ID formats: malformed inputs return 400; nonexistent numeric IDs return 404 | Pass |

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
| UC3-13 | Malformed reservation JSON: returns 400 with structured problem details | Pass |
| UC3-14 | Identical reservation interval: returns 409 Conflict | Pass |
| UC3-15 | Reservation overlaps the beginning of an existing reservation: returns 409 Conflict | Pass |
| UC3-16 | Reservation completely inside an existing reservation: returns 409 Conflict | Pass |
| UC3-17 | Reservation completely surrounds an existing reservation: returns 409 Conflict | Pass |
| UC3-18 | Reservation ends exactly when another reservation starts: returns 201 Created with confirmed status | Pass |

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
| UC4-08 | Unsupported payment method: returns 400 without triggering payment | Pass |
| UC4-09 | Missing, empty or whitespace-only payment method: returns 400 without triggering payment | Pass |
| UC4-10 | Overlapping reservation payment prevention: only the valid reservation triggers payment | Pass |
| UC4-11 | Invalid reservation payment prevention: invalid reservations do not trigger payment | Pass |
| UC4-12 | Stripe provider failure: returns 502 and no payment record is created | Pass |
| UC4-13 | Payment records after retry: both failed and successful payment attempts are preserved | Pass |
| UC4-14 | Maximum-duration pricing: washer costs $40 and dryer costs $24; API, database and gateway amounts match | Pass |

### UC5: Machine Status Simulation

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| UC5-01 | An admin can change an available machine to reserved; the API and database reflect the new status | Pass |
| UC5-02 | An admin can change a reserved machine to in use | Pass |
| UC5-03 | An admin can return an in-use machine to available | Pass |
| UC5-04 | An admin can mark an available machine as out of service | Pass |
| UC5-05 | An admin can restore an out-of-service machine to available | Pass |
| UC5-06 | Invalid, empty, lowercase and whitespace-only statuses return 400 and leave the status unchanged | Pass |
| UC5-07 | Customers attempting to change machine status receive 403; status remains unchanged | Pass |
| UC5-08 | Signed-out users attempting to change machine status receive 401; status remains unchanged | Pass |
| UC5-09 | Booking a reserved machine returns 409 without triggering payment | Pass |
| UC5-10 | Booking an in-use machine returns 409 without triggering payment | Pass |
| UC5-11 | Booking an out-of-service machine returns 409 without triggering payment | Pass |
| UC5-12 | Restoring available status allows a previously rejected booking to succeed with 201 | Pass |
| UC5-13 | Updating a nonexistent machine returns 404 | Pass |
| UC5-14 | Repeatedly saving the same status succeeds without changing that status | Pass |
| UC5-15 | Missing and null statuses return 400 and leave the status unchanged | Pass |
| UC5-16 | Manual status changes preserve an existing confirmed reservation and successful payment without triggering a refund; the reservation remains visible to the customer | Pass |
| UC5-17 | Changing one machine status leaves other machines unchanged | Pass |
| UC5-18 | Availability filtering excludes reserved, in-use and out-of-service machines and includes them again when restored to available | Pass |
| UC5-19 | Updating machine status without a CSRF token returns 403 and leaves the status unchanged | Pass |
| UC5-20 | An admin can update a dryer status; the API and database reflect the change | Pass |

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
| UC10-05 | Asking for unavailable machines returns busy, reserved, broken and deactivated machines, not free ones | Pass |
| UC10-06 | Asking for both machine types returns free washers and free dryers | Pass |
| UC10-07 | Asking for one specific status returns only machines with that status | Pass |
| UC10-08 | Asking for several statuses returns machines with any of them | Pass |
| UC10-09 | If the AI service is unavailable the customer gets 503 and the normal filters still work | Pass |
| UC10-10 | A blank or over-long query returns 400 without calling the AI | Pass |

### Section 5.2: Database integrity

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| DB-01 | Duplicate customer email is rejected | Pass |
| DB-02 | Invalid customer role is rejected | Pass |
| DB-03 | Duplicate machine name is rejected | Pass |
| DB-04 | Invalid machine type is rejected | Pass |
| DB-05 | Invalid machine status is rejected | Pass |
| DB-06 | Reservation with nonexistent customer is rejected | Pass |
| DB-07 | Reservation with nonexistent machine is rejected | Pass |
| DB-08 | Reservation with NULL machine ID is rejected | Pass |
| DB-09 | Invalid reservation status is rejected | Pass |
| DB-10 | Reservation ending before its start is rejected | Pass |
| DB-11 | Overlapping confirmed reservations are rejected by PostgreSQL | Pass |
| DB-12 | Adjacent reservations are accepted | Pass |
| DB-13 | Payment with nonexistent reservation is rejected | Pass |
| DB-14 | Negative payment amount is rejected | Pass |
| DB-15 | Invalid payment status is rejected | Pass |
| DB-16 | Duplicate successful payment for one reservation is rejected | Pass |
| DB-17 | Notification with nonexistent customer is rejected | Pass |
| DB-18 | Zero payment amount is rejected | Pass |
| DB-19 | Payment Failed reservation does not block another booking | Pass |
| DB-20 | Cancelled reservation does not block another booking | Pass |
| DB-21 | Equal reservation start and end times are rejected | Pass |

### Section 5.3: Transactions and concurrency

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| TX-01 | Two simultaneous identical bookings return one 201 and one 409, with one confirmed reservation and one successful payment | Pass |
| TX-02 | Simultaneous partially overlapping bookings allow only one success and one payment | Pass |
| TX-03 | Concurrent bookings on different machines both succeed | Pass |
| TX-04 | Concurrent adjacent reservations both succeed | Pass |
| TX-05 | Simultaneous duplicate requests from the same customer allow only one success and one payment | Pass |
| TX-06 | Five competing customers produce one 201 and four 409 responses, with one reservation and one payment | Pass |
| TX-07 | A declined payment returns 402 and releases the slot for a subsequent successful checkout | Pass |
| TX-08 | A payment provider exception returns 502 and rolls back local reservation and payment records without creating a notification | Pass |

### Sections 5.4 and 5.5: Application security

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| SEC-01 | Registration cannot assign the ADMIN role; the stored role remains CUSTOMER | Pass |
| SEC-02 | SQL injection attempts in login credentials return 401 | Pass |
| SEC-03 | SQL injection attempt in machine type filter returns 400 and existing machine remains accessible | Pass |
| SEC-04 | SQL-like registration name is stored as literal data without damaging customer records | Pass |
| SEC-05 | Customer name longer than 100 characters returns 400 and creates no account | Pass |
| SEC-06 | Customer cannot deactivate a machine; request returns 403 and machine remains active | Pass |
| SEC-07 | Administrator cannot access customer reservations; request returns 403 | Pass |
| SEC-08 | Administrator cannot access customer notifications; request returns 403 | Pass |
| SEC-09 | Administrator cannot create customer reservations; request returns 403 | Pass |
| SEC-10 | Session response does not expose passwords or password hashes | Pass |
| SEC-11 | Admin dashboard does not expose password hashes | Pass |
| SEC-12 | Validation errors do not expose rejected passwords or stack traces | Pass |
| SEC-13 | Malformed registration JSON returns 400 without exposing internal exception details | Pass |
| SEC-14 | Unauthenticated requests to protected endpoints return 401 | Pass |
| SEC-15 | Admin machine update without CSRF token returns 403 and leaves status unchanged | Pass |

### Section 7: Performance, reliability and observability

| ID | Test case (expected behaviour) | Result |
|---|---|---|
| OBS-01 | The health endpoint reports the service as UP without signing in | Pass |
| OBS-02 | The health endpoint hides component details from anonymous callers | Pass |
| OBS-03 | An admin sees the database component reported as UP in the health report | Pass |
| OBS-04 | Each API call is logged with its method, path, status and duration | Pass |
| OBS-05 | A request rejected by security is logged with its 401 status | Pass |
| OBS-06 | A confirmed reservation is logged with its id, customer, machine, blocks and amount | Pass |
| OBS-07 | A declined payment is logged as a warning | Pass |
| OBS-08 | Logs identify a customer by database id and contain no email addresses | Pass |
| OBS-09 | A failing payment provider returns 502 as problem JSON and is logged as an error | Pass |
| OBS-10 | An unknown API path returns 404 rather than a server error | Pass |
| OBS-11 | The connection pool is bounded to 20 connections with a 10-second timeout | Pass |

## Differences from the Milestone 1 design document

Three tests check behaviour that differs from what the Milestone 1 design document described. The application's behaviour is the intended one, and the design document will be updated to match.

| ID | Design document | Application |
|---|---|---|
| UC2-01 | Browsing machines is public | Customers sign in before browsing machines |
| UC3-03 | Machines are bookable up to 14 days ahead | There is no limit on how far ahead a machine can be booked |
| UC3-05 | Reservations are aligned to 30-minute blocks | A reservation can start at any minute; its length must be in 30-minute blocks |

## Testing limitations

- Payment gateway responses are mocked; live Stripe sandbox transactions are not verified by this suite.

- Reservation overlap coverage includes sequential requests and concurrent MockMvc requests using independent transactions. This is not a production load test; simultaneous administrator deactivation during checkout is not covered.

- Machine status changes are manual; the suite verifies reservation preservation but does not verify physical usage against reservation schedules.

- Browser-based end-to-end testing, XSS rendering and AI-specific security verification are outside the scope of this suite. Log assertions check the lines the application writes, not log collection or retention in a deployed environment, and the suite does not load-test the connection pool or measure response times under contention. Local rollback tests do not establish atomicity across Stripe and PostgreSQL.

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
