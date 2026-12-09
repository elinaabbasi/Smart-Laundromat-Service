-- Customers and admins who can sign in. Passwords are stored only as hashes.
CREATE TABLE IF NOT EXISTS customers (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    email VARCHAR(254) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL
);

-- The role decides what a person may do. New accounts are customers.
ALTER TABLE customers ADD COLUMN IF NOT EXISTS role VARCHAR(8) NOT NULL DEFAULT 'CUSTOMER'
    CHECK (role IN ('CUSTOMER', 'ADMIN'));

-- The customer id in Stripe test mode.
ALTER TABLE customers ADD COLUMN IF NOT EXISTS stripe_test_customer_id TEXT;

-- Reservations. The status is Confirmed, Payment Failed or Cancelled.
CREATE TABLE IF NOT EXISTS reservations (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id BIGINT NOT NULL REFERENCES customers(id),
    machine VARCHAR(100) NOT NULL,
    starts_at TIMESTAMPTZ NOT NULL,
    ends_at TIMESTAMPTZ NOT NULL CHECK (ends_at > starts_at),
    status VARCHAR(30) NOT NULL DEFAULT 'Confirmed'
);

-- Speeds up finding a customer reservations in time order.
CREATE INDEX IF NOT EXISTS reservations_customer_start
    ON reservations (customer_id, starts_at);


-- UC2: Store washing and drying machines.
CREATE TABLE IF NOT EXISTS machines (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name VARCHAR(100) NOT NULL UNIQUE,
    type VARCHAR(10) NOT NULL
        CHECK (type IN ('WASHER', 'DRYER')),
    status VARCHAR(20) NOT NULL DEFAULT 'AVAILABLE'
        CHECK (status IN (
            'AVAILABLE',
            'RESERVED',
            'IN_USE',
            'OUT_OF_SERVICE'
        ))
);

-- active is false for a deactivated machine, which customers see as UNAVAILABLE.
ALTER TABLE machines ADD COLUMN IF NOT EXISTS active BOOLEAN NOT NULL DEFAULT TRUE;

-- Seed an empty inventory. Renaming a sample machine must not recreate it on restart.
-- Add the sample machines only if the table is empty.
INSERT INTO machines (name, type, status)
SELECT name, type, status
FROM (VALUES
    ('Washer 01', 'WASHER', 'AVAILABLE'),
    ('Washer 02', 'WASHER', 'AVAILABLE'),
    ('Washer 03', 'WASHER', 'IN_USE'),
    ('Washer 04', 'WASHER', 'OUT_OF_SERVICE'),
    ('Dryer 01', 'DRYER', 'AVAILABLE'),
    ('Dryer 02', 'DRYER', 'AVAILABLE'),
    ('Dryer 03', 'DRYER', 'RESERVED')
) AS samples(name, type, status)
WHERE NOT EXISTS (SELECT 1 FROM machines)
ON CONFLICT (name) DO NOTHING;

-- Speeds up filtering machines by type and status.
CREATE INDEX IF NOT EXISTS machines_type_status
    ON machines (type, status);



-- UC3: Link reservations to machines using their IDs.
ALTER TABLE reservations
ADD COLUMN IF NOT EXISTS machine_id BIGINT
REFERENCES machines(id);

-- Link existing reservations to their matching machines.
-- Old rows only have the machine name, so look up each machine id.
UPDATE reservations r
SET machine_id = m.id
FROM machines m
WHERE r.machine = m.name
  AND r.machine_id IS NULL;

-- Every reservation now has a machine, so the column is required.
ALTER TABLE reservations
    ALTER COLUMN machine_id SET NOT NULL;

-- Enable support for exclusion constraints using BIGINT values.
CREATE EXTENSION IF NOT EXISTS btree_gist;

-- Prevent overlapping confirmed reservations for the same machine.
-- Use a single-quoted body so Spring keeps the block together.
DO '
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = ''reservations_no_overlap''
          AND conrelid = ''reservations''::regclass
    ) THEN
        ALTER TABLE reservations
        ADD CONSTRAINT reservations_no_overlap
        EXCLUDE USING gist (
            machine_id WITH =,
            tstzrange(starts_at, ends_at, ''[)'') WITH &&
        ) WHERE (status = ''Confirmed'');
    END IF;
END;
';

-- One row for every payment attempt on a reservation.
CREATE TABLE IF NOT EXISTS reservation_payments (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    reservation_id BIGINT NOT NULL REFERENCES reservations(id),
    amount_cents INTEGER NOT NULL CHECK (amount_cents > 0),
    currency VARCHAR(3) NOT NULL,
    status VARCHAR(9) NOT NULL CHECK (status IN ('SUCCEEDED', 'FAILED')),
    attempted_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Speeds up finding the latest payment for a reservation.
CREATE INDEX IF NOT EXISTS reservation_payments_latest
    ON reservation_payments (reservation_id, id DESC);

-- A reservation can have at most one successful payment.
CREATE UNIQUE INDEX IF NOT EXISTS reservation_payments_one_success
    ON reservation_payments (reservation_id) WHERE status = 'SUCCEEDED';

-- The payment id in Stripe. It is needed to refund the payment.
ALTER TABLE reservation_payments
    ADD COLUMN IF NOT EXISTS stripe_payment_intent_id TEXT;


-- UC6: Notifications

CREATE TABLE IF NOT EXISTS notifications (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id BIGINT NOT NULL REFERENCES customers(id),
    message VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Speeds up loading a customer newest notifications.
CREATE INDEX IF NOT EXISTS notifications_customer_created
    ON notifications (customer_id, created_at DESC);


-- UC8: Allow REFUNDED payments. Replace the original status check with one that includes it.
ALTER TABLE reservation_payments DROP CONSTRAINT IF EXISTS reservation_payments_status_check;
ALTER TABLE reservation_payments DROP CONSTRAINT IF EXISTS reservation_payments_status_allowed;
ALTER TABLE reservation_payments ADD CONSTRAINT reservation_payments_status_allowed
    CHECK (status IN ('SUCCEEDED', 'FAILED', 'REFUNDED'));
-- Enforce valid reservation statuses.
ALTER TABLE reservations
    DROP CONSTRAINT IF EXISTS reservations_status_allowed;

ALTER TABLE reservations
    ADD CONSTRAINT reservations_status_allowed
    CHECK (
        status IN (
            'Confirmed',
            'Payment Failed',
            'Cancelled'
        )
    );

-- Initialize the shared session tables once, even if several instances start together.
DO '
BEGIN
    PERFORM pg_advisory_xact_lock(hashtext(''smart-laundromat/spring-session-schema''));

    CREATE TABLE IF NOT EXISTS spring_session (
        primary_id CHAR(36) PRIMARY KEY,
        session_id CHAR(36) NOT NULL,
        creation_time BIGINT NOT NULL,
        last_access_time BIGINT NOT NULL,
        max_inactive_interval INT NOT NULL,
        expiry_time BIGINT NOT NULL,
        principal_name VARCHAR(254)
    );

    CREATE UNIQUE INDEX IF NOT EXISTS spring_session_ix1 ON spring_session (session_id);
    CREATE INDEX IF NOT EXISTS spring_session_ix2 ON spring_session (expiry_time);
    CREATE INDEX IF NOT EXISTS spring_session_ix3 ON spring_session (principal_name);

    CREATE TABLE IF NOT EXISTS spring_session_attributes (
        session_primary_id CHAR(36) NOT NULL REFERENCES spring_session(primary_id) ON DELETE CASCADE,
        attribute_name VARCHAR(200) NOT NULL,
        attribute_bytes BYTEA NOT NULL,
        PRIMARY KEY (session_primary_id, attribute_name)
    );
END;
';

-- Failed sign-in attempts, used to slow down password guessing (see LoginThrottle).
-- Kept in the database so every app instance sees the same counts.
CREATE TABLE IF NOT EXISTS login_failures (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email VARCHAR(254) NOT NULL,
    ip VARCHAR(45) NOT NULL,
    failed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS login_failures_email ON login_failures (email, failed_at);
CREATE INDEX IF NOT EXISTS login_failures_ip ON login_failures (ip, failed_at);
CREATE INDEX IF NOT EXISTS login_failures_failed_at ON login_failures (failed_at);

-- Account status. An admin can disable a customer account: it can no longer sign in, and any
-- session it already has ends on its next request (see SessionAccountCheck).
ALTER TABLE customers ADD COLUMN IF NOT EXISTS active BOOLEAN NOT NULL DEFAULT TRUE;

-- Lecture 7: shopping cart. Each customer has one cart, saved in the database so it survives
-- signing out and works on every device. A cart item is one machine for one time slot.
-- The cart holds no prices: they are worked out again from the current rates every time.
CREATE TABLE IF NOT EXISTS carts (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id BIGINT NOT NULL UNIQUE REFERENCES customers(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS cart_items (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    cart_id BIGINT NOT NULL REFERENCES carts(id) ON DELETE CASCADE,
    machine_id BIGINT NOT NULL REFERENCES machines(id) ON DELETE CASCADE,
    starts_at TIMESTAMPTZ NOT NULL,
    ends_at TIMESTAMPTZ NOT NULL CHECK (ends_at > starts_at),
    added_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    -- The same slot cannot be in the cart twice.
    UNIQUE (cart_id, machine_id, starts_at)
);

-- Lecture 7: orders. Checkout turns the cart into one order with one payment.
-- The order keeps the prices it was charged, even if the rates change later.
-- Status: PENDING_PAYMENT -> PAID or PAYMENT_FAILED (see Order.Status).
CREATE TABLE IF NOT EXISTS orders (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id BIGINT NOT NULL REFERENCES customers(id),
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING_PAYMENT'
        CHECK (status IN ('PENDING_PAYMENT', 'PAID', 'PAYMENT_FAILED')),
    subtotal_cents INTEGER NOT NULL CHECK (subtotal_cents > 0),
    tax_cents INTEGER NOT NULL CHECK (tax_cents >= 0),
    total_cents INTEGER NOT NULL,
    currency VARCHAR(3) NOT NULL,
    stripe_payment_intent_id TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (total_cents = subtotal_cents + tax_cents)
);
CREATE INDEX IF NOT EXISTS orders_customer_created ON orders (customer_id, created_at DESC);

-- Each reservation made at checkout is one line of its order, with the price and tax it was
-- charged. Reservations made before orders existed have no order.
ALTER TABLE reservations ADD COLUMN IF NOT EXISTS order_id BIGINT REFERENCES orders(id);
ALTER TABLE reservations ADD COLUMN IF NOT EXISTS price_cents INTEGER;
ALTER TABLE reservations ADD COLUMN IF NOT EXISTS tax_cents INTEGER;
CREATE INDEX IF NOT EXISTS reservations_order ON reservations (order_id);
