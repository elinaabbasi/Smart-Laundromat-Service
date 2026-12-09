// Smart Laundromat page script.
// It handles sign-in, the customer pages (machines, reservations, notifications) and the admin dashboard.
// get(id) is a short way to find an element by its id.
const get = (id) => document.getElementById(id);

// The sign-in and register forms.
const signInForm = get('sign-in-form');
const registerForm = get('register-form');
// Tells other open tabs when someone signs in or out, so they refresh too.
const accountChanges = typeof BroadcastChannel === 'function'
  ? new BroadcastChannel('laundromat-account')
  : null;
// The account request in progress, so an older one can be cancelled.
let accountLoad;

// Turns a value like IN_USE into "In Use" for display.
function formatLabel(value) {
  return value.replaceAll('_', ' ').toLowerCase()
    .replace(/\b[a-z]/g, (letter) => letter.toUpperCase());
}

// Shows a message in the element with this id. An empty message hides it.
function showMessage(id, message = '') {
  setMessage(get(id), message);
}

// The same, for an element we already have.
function setMessage(element, message = '') {
  element.textContent = message;
  element.hidden = !message;
}

// Shows the sign-in panel, with an optional message.
function showSignIn(message = '') {
  get('loading').hidden = true;
  get('dashboard').hidden = true;
  get('account').hidden = false;
  get('register-panel').hidden = true;
  get('sign-in-panel').hidden = false;
  showMessage('sign-in-error');
  showMessage('sign-in-notice', message);
}

// Empties the dashboard so one person's data is never shown to the next person.
function clearDashboard() {
  showMessage('account-name');
  get('reservation-list').replaceChildren();
  get('notification-list').replaceChildren();
  get('ai-query').value = '';
  get('reservation-form').reset();
  get('admin-machine-list').replaceChildren();
  get('admin-reservation-list').replaceChildren();
  get('admin-payment-list').replaceChildren();
  get('admin-customer-list').replaceChildren();
}

// Sends a request to the server. The session cookie is sent by the browser automatically;
// the page never reads or stores the session id itself.
// A 401 means the server no longer has a valid session for this browser (it expired after
// 30 minutes without activity, or the user signed out in another tab), so the page goes
// back to the sign-in panel. Sign-in itself is skipped, because a 401 there means a wrong password.
async function apiFetch(url, options) {
  const response = await fetch(url, options);
  if (response.status === 401 && !url.startsWith('/api/login')) {
    const problem = await response.clone().json().catch(() => null);
    endSession(problem);
  }
  return response;
}

// Clears the page and shows sign-in after the server rejects the session.
function endSession(problem) {
  const wasSignedIn = !get('dashboard').hidden;
  clearDashboard();
  if (problem?.code === 'SESSION_EXPIRED') {
    // The server says why: the session timed out, or the account was changed.
    showSignIn(problem.detail || 'Your session has expired. Sign in again.');
  } else if (wasSignedIn) {
    showSignIn('Your session has ended. Sign in again.');
  } else {
    showSignIn();
  }
}

// Formats an amount in cents as money, for example $5.00.
function formatPaymentAmount(payment) {
  return new Intl.NumberFormat('en-CA', {
    style: 'currency',
    currency: payment.currency
  }).format(payment.amountCents / 100);
}

// Shows a reservation's start and end time in the user's own time zone.
function showReservationTime(row, reservation) {
  const start = new Date(reservation.startsAt);
  const end = new Date(reservation.endsAt);
  const startTime = row.querySelector('.start-time');
  const endTime = row.querySelector('.end-time');
  startTime.dateTime = reservation.startsAt;
  endTime.dateTime = reservation.endsAt;

  // A booking that crosses midnight shows the date on both times.
  if (localDateValue(start) !== localDateValue(end)) {
    const dateOptions = { dateStyle: 'medium', timeStyle: 'short' };
    startTime.textContent = start.toLocaleString(undefined, dateOptions);
    endTime.textContent = end.toLocaleString(undefined, dateOptions);
    return;
  }

  // A same-day booking shows the date once, then the start and end times.
  const timeOptions = { hour: 'numeric', minute: '2-digit' };
  const sameOffset = start.getTimezoneOffset() === end.getTimezoneOffset();
  if (!sameOffset) timeOptions.timeZoneName = 'short';
  const startLabel = start.toLocaleTimeString('en-US', timeOptions).replace(/\s/g, ' ');
  // Leave AM or PM off the start time when it matches the end time, for example 2:00 to 3:30 PM.
  const samePeriod = (start.getHours() < 12) === (end.getHours() < 12);
  startTime.textContent = sameOffset && samePeriod ? startLabel.replace(/ [AP]M$/, '') : startLabel;
  endTime.textContent = end.toLocaleTimeString('en-US', timeOptions).replace(/\s/g, ' ');

  const date = start.toLocaleDateString('en-US', { dateStyle: 'medium' });
  row.querySelector('.reservation-time').replaceChildren(date + ' • ', startTime, '–', endTime);
}

// Shows the customer's reservations.
function showReservations(customer) {
  const list = get('reservation-list');
  const template = get('reservation-template');
  list.replaceChildren();

  // One row per reservation, copied from the page template.
  for (const reservation of customer.reservations) {
    const row = template.content.cloneNode(true);
    row.querySelector('h3').textContent = reservation.machine;
    row.querySelector('.reservation-status').textContent = formatLabel(reservation.status);

    showReservationTime(row, reservation);
    const summary = row.querySelector('.payment-summary');
    if (reservation.payment?.status === 'SUCCEEDED') {
      summary.textContent = 'Payment completed · ' + formatPaymentAmount(reservation.payment);
      summary.hidden = false;
    } else if (reservation.payment?.status === 'REFUNDED') {
      summary.textContent = 'Refunded · ' + formatPaymentAmount(reservation.payment);
      summary.hidden = false;
    }

    // Upcoming confirmed bookings can be cancelled. The server checks this again.
    const cancel = row.querySelector('.cancel-reservation');
    if (reservation.status === 'Confirmed' && new Date(reservation.startsAt) > new Date()) {
      cancel.hidden = false;
      const error = row.querySelector('.reservation-error');
      cancel.addEventListener('click', () => cancelReservation(reservation, cancel, error));
    }
    list.append(row);
  }

  get('empty-reservations').hidden = customer.reservations.length > 0;
}


// Cancels one of the customer's upcoming reservations. A paid booking is refunded.
async function cancelReservation(reservation, button, error) {
  if (!window.confirm(`Cancel your ${reservation.machine} reservation? A paid booking is refunded.`)) return;
  button.disabled = true;
  setMessage(error);
  try {
    const response = await submitWithCsrf(`/api/reservations/${reservation.id}/cancel`);
    if (response.status === 401) return;
    if (!response.ok) {
      // The server explains why, for example the booking has already started.
      const problem = await response.json().catch(() => null);
      throw new Error(problem?.detail ?? 'Could not cancel the reservation. Please try again.');
    }
    await reloadReservations();
    loadNotifications();
  } catch (failure) {
    setMessage(error, failure instanceof TypeError ? 'Could not connect. Please try again.' : failure.message);
    button.disabled = false;
  }
}

// Reloads the customer's reservations list from the server.
async function reloadReservations() {
  const response = await apiFetch('/api/reservations', { cache: 'no-store' });
  if (response.ok) showReservations(await response.json());
}

// UC6: show the customer's notifications.
async function loadNotifications() {
  const list = get('notification-list');
  showMessage('notification-error');

  try {
    const response = await apiFetch('/api/notifications', { cache: 'no-store' });
    if (!response.ok) throw new Error();
    const notifications = await response.json();

    list.replaceChildren();
    // One list item per notification, with its time.
    for (const notification of notifications) {
      const item = document.createElement('li');

      const message = document.createElement('p');
      message.textContent = notification.message;

      const time = document.createElement('time');
      time.dateTime = notification.createdAt;
      time.textContent = new Date(notification.createdAt).toLocaleString(undefined, {
        dateStyle: 'medium',
        timeStyle: 'short'
      });

      item.append(message, time);
      list.append(item);
    }
    get('empty-notifications').hidden = notifications.length > 0;
  } catch {
    showMessage('notification-error', 'Could not load notifications. Please try again.');
  }
}



// Shows the admin dashboard or the customer dashboard, depending on the role.
function showDashboard(account, isAdmin) {
  const heading = get('dashboard-title');
  heading.textContent = isAdmin
    ? 'Admin dashboard'
    : `${account.name}'s Dashboard`;
  get('customer-reservations').hidden = isAdmin;
  get('customer-machines').hidden = isAdmin;
  get('customer-notifications').hidden = isAdmin;
  get('admin-summary').hidden = !isAdmin;
  get('admin-machines').hidden = !isAdmin;
  get('admin-reservations').hidden = !isAdmin;
  get('admin-payments').hidden = !isAdmin;
  get('admin-customers').hidden = !isAdmin;

  if (isAdmin) {
    showAdminDashboard(account);
  } else {
    reservationPricing = account.pricing ?? defaultReservationPricing;
    showReservations(account);
    loadMachines();
    loadNotifications();
  }
  showMessage('sign-out-error');
  get('loading').hidden = true;
  get('account').hidden = true;
  get('dashboard').hidden = false;
  heading.focus();
}

// Checks who is signed in and loads their dashboard. Shows the sign-in page if nobody is.
async function loadAccount() {
  accountLoad?.abort();
  accountLoad = new AbortController();
  const { signal } = accountLoad;
  const options = { cache: 'no-store', signal };
  get('dashboard').hidden = true;
  get('account').hidden = true;
  get('loading').hidden = false;
  get('retry').hidden = true;
  showMessage('loading-error');
  showMessage('loading-message', 'Loading your account…');

  try {
    // Ask the server who is signed in. A 401 means nobody is.
    // apiFetch has already shown the sign-in panel for a 401.
    const session = await apiFetch('/api/session', options);
    if (session.status === 401) return;
    if (!session.ok) throw new Error();
    const { role } = await session.json();
    const isAdmin = role === 'ADMIN';
    // Admins load the admin dashboard. Customers load their reservations.
    const page = isAdmin ? '/api/admin' : '/api/reservations';
    const response = await apiFetch(page, options);
    if (response.status === 401) return;
    if (!response.ok) throw new Error();
    const account = await response.json();
    // Ignore the answer if a newer request has replaced this one.
    if (!signal.aborted) showDashboard(account, isAdmin);
  } catch {
    if (signal.aborted) return;
    showMessage('loading-message');
    showMessage('loading-error', 'We could not load your account. Please try again.');
    get('retry').hidden = false;
  }
}

// Spring Security requires a CSRF token for write requests. This gets one, then sends the request.
async function submitWithCsrf(url, body, contentType, method = 'POST') {
  const response = await apiFetch('/api/csrf', { cache: 'no-store' });
  if (!response.ok) throw new Error('Could not connect. Please try again.');

  const { headerName, token } = await response.json();
  const headers = { [headerName]: token };
  if (contentType) headers['Content-Type'] = contentType;
  return apiFetch(url, { method, headers, body });
}

// Builds one machine card for the admin. With no machine it is a blank form for a new one.
function adminMachineCard(machine) {
  const card = get('admin-machine-template').content.firstElementChild.cloneNode(true);
  const title = card.querySelector('h3');
  const form = card.querySelector('form');
  const fields = form.elements;
  const fieldset = card.querySelector('fieldset');
  const saveButton = card.querySelector('[type="submit"]');
  const activationButton = card.querySelector('.machine-activation');
  const inactiveLabel = card.querySelector('.machine-inactive');
  const notice = card.querySelector('.notice');
  const error = card.querySelector('.error');
  const url = machine ? `/api/admin/machines/${machine.id}` : '/api/admin/machines';

  // Shows the Deactivate or Reactivate button.
  function showActivation(active) {
    inactiveLabel.hidden = active;
    activationButton.value = active ? 'deactivate' : 'reactivate';
    activationButton.textContent = active ? 'Deactivate machine' : 'Reactivate machine';
    activationButton.hidden = false;
  }

  // Fills the card with a machine's saved details.
  function showMachine(saved) {
    title.textContent = saved.name;
    fields.name.value = saved.name;
    fields.type.value = saved.type;
    fields.status.value = saved.status;
    showActivation(saved.active);
  }

  // Saves the machine, or deactivates or reactivates it, and shows the result on the card.
  async function save(action) {
    // No action means save the form. An action means deactivate or reactivate.
    const path = action ? `${url}/${action}` : url;
    const method = machine && !action ? 'PUT' : 'POST';
    const body = action ? undefined : JSON.stringify(Object.fromEntries(new FormData(form)));
    let focusTarget = action ? activationButton : (machine ? saveButton : fields.name);
    setMessage(notice);
    setMessage(error);
    fieldset.disabled = true;

    try {
      const response = await submitWithCsrf(path, body, action ? undefined : 'application/json', method);
      // Turn the server's error codes into messages the admin can understand.
      if (response.status === 409) throw new Error('A machine already uses that name.');
      if (response.status === 400) throw new Error('Enter a machine name and choose a valid type and status.');
      if (response.status === 404) throw new Error('Machine not found. Reload the dashboard and try again.');
      if (action === 'deactivate' && (response.status === 502 || response.status === 503)) {
        throw new Error('Stripe could not refund this machine’s reservations, so it is still active. Please try again.');
      }
      if (response.status === 401) {
        throw new Error('Your session ended. Sign in again to manage machines.');
      }
      if (response.status === 403) {
        const problem = await response.json().catch(() => null);
        throw new Error(problem?.detail ?? 'The current account cannot manage machines.');
      }
      if (!response.ok) throw new Error('Could not save the machine. Please try again.');
      const saved = await response.json();

      // Show the result: a machine switched on or off, saved changes, or a newly added machine.
      if (action) {
        showActivation(saved.active);
        setMessage(notice, saved.active
          ? 'Machine reactivated.'
          : 'Machine deactivated. Any upcoming reservations were cancelled, refunded and their customers notified.');
      } else if (machine) {
        showMachine(saved);
        setMessage(notice, 'Changes saved.');
      } else {
        const savedCard = adminMachineCard(saved);
        setMessage(savedCard.querySelector('.notice'), saved.name + ' added.');
        card.replaceWith(savedCard);
        focusTarget = savedCard.querySelector('input[name="name"]');
        loadSummary();
      }
    } catch (failure) {
      setMessage(error, failure instanceof TypeError ? 'Could not connect. Please try again.' : failure.message);
    } finally {
      fieldset.disabled = false;
      if (document.activeElement === document.body) {
        focusTarget.focus();
      }
    }
  }

  saveButton.textContent = machine ? 'Save changes' : 'Add machine';
  if (machine) {
    showMachine(machine);
  } else {
    card.id = 'admin-machine-draft';
    title.textContent = 'New machine';
  }
  form.addEventListener('submit', (event) => {
    event.preventDefault();
    save();
  });
  activationButton.addEventListener('click', () => {
    save(activationButton.value);
  });
  return card;
}

// The Add Machine button opens one blank card at the end of the list.
get('admin-add-machine').addEventListener('click', () => {
  let draft = get('admin-machine-draft');
  if (!draft) {
    draft = adminMachineCard();
    get('admin-machine-list').append(draft);
  }
  draft.querySelector('input[name="name"]').focus();
});

// Loads the summary counts for the admin dashboard.
async function loadSummary() {
  const stats = get('admin-summary-stats');
  showMessage('admin-summary-error');

  try {
    const response = await apiFetch('/api/admin/summary', { cache: 'no-store' });
    if (response.status === 401 || response.status === 403) {
      throw new Error('Your session may have expired. Sign in again to view the summary.');
    }
    if (!response.ok) throw new Error('The analytics summary could not be retrieved. Please try again.');
    const summary = await response.json();

    get('summary-machines').textContent = summary.machines;
    get('summary-reservations').textContent = summary.reservations;
    get('summary-completed-payments').textContent = summary.completedPayments;
    stats.hidden = false;
  } catch (error) {
    stats.hidden = true;
    showMessage('admin-summary-error', error instanceof TypeError ? 'Could not connect. Please try again.' : error.message);
  }
}

// Fills in the admin dashboard: summary, machines, reservations and payments.
function showAdminDashboard(account) {
  loadSummary();

  // Machine cards.
  const machines = get('admin-machine-list');
  machines.replaceChildren();
  for (const machine of account.machines) machines.append(adminMachineCard(machine));

  // Reservations table.
  const reservations = get('admin-reservation-list');
  reservations.replaceChildren();
  for (const reservation of account.reservations) {
    const row = get('admin-reservation-template').content.cloneNode(true);
    row.querySelector('.reservation-id').textContent = reservation.id;
    row.querySelector('.reservation-machine').textContent = reservation.machine;
    row.querySelector('.customer-name').textContent = reservation.customerName;
    row.querySelector('.customer-email').textContent = reservation.customerEmail;
    row.querySelector('.admin-reservation-status').textContent = formatLabel(reservation.status);
    showReservationTime(row, reservation);
    reservations.append(row);
  }
  get('admin-reservations-empty').hidden = account.reservations.length > 0;
  get('admin-reservations-table').hidden = account.reservations.length === 0;

  // Payments table.
  const payments = get('admin-payment-list');
  payments.replaceChildren();
  for (const payment of account.payments) {
    const row = payments.insertRow();
    const time = document.createElement('time');
    time.dateTime = payment.attemptedAt;
    time.textContent = new Date(payment.attemptedAt).toLocaleString(undefined, {
      dateStyle: 'medium',
      timeStyle: 'short'
    });
    row.insertCell().textContent = payment.id;
    row.insertCell().textContent = payment.reservationId;
    row.insertCell().textContent = formatPaymentAmount(payment) + ' ' + payment.currency;
    row.insertCell().textContent = formatLabel(payment.status);
    row.insertCell().append(time);
  }
  get('admin-payments-empty').hidden = account.payments.length > 0;
  get('admin-payments-table').hidden = account.payments.length === 0;

  showAdminCustomers(account.customers);
}

// Accounts table. Customers can be disabled or enabled; admin accounts cannot.
function showAdminCustomers(customers) {
  const list = get('admin-customer-list');
  list.replaceChildren();
  showMessage('admin-customers-error');
  for (const customer of customers) {
    const row = list.insertRow();
    row.insertCell().textContent = customer.name;
    row.insertCell().textContent = customer.email;
    row.insertCell().textContent = formatLabel(customer.role);
    row.insertCell().textContent = customer.active ? 'Active' : 'Disabled';
    const action = row.insertCell();
    if (customer.role !== 'CUSTOMER') continue;

    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'secondary';
    button.textContent = customer.active ? 'Disable' : 'Enable';
    button.addEventListener('click', () => setCustomerActive(customer, button));
    action.append(button);
  }
}

// Disables or enables one customer account, then redraws its row.
async function setCustomerActive(customer, button) {
  const verb = customer.active ? 'disable' : 'enable';
  if (customer.active && !window.confirm(`Disable ${customer.email}? They will be signed out and cannot sign in.`)) {
    return;
  }
  button.disabled = true;
  showMessage('admin-customers-error');
  try {
    const response = await submitWithCsrf(`/api/admin/customers/${customer.id}/${verb}`);
    if (response.status === 401) return;
    if (!response.ok) {
      const problem = await response.json().catch(() => null);
      throw new Error(problem?.detail ?? 'Could not change the account. Please try again.');
    }
    // Reload the dashboard so every table shows the new state.
    const dashboard = await apiFetch('/api/admin', { cache: 'no-store' });
    if (dashboard.ok) showAdminCustomers((await dashboard.json()).customers);
  } catch (failure) {
    showMessage('admin-customers-error',
      failure instanceof TypeError ? 'Could not connect. Please try again.' : failure.message);
    button.disabled = false;
  }
}

// Register form: creates the account, then shows the sign-in panel.
registerForm.addEventListener('submit', async (event) => {
  event.preventDefault();
  const button = get('register-button');
  const switchButton = get('show-sign-in');
  button.disabled = true;
  switchButton.disabled = true;
  showMessage('register-error');

  // Read the form fields. Spaces around the email are removed.
  const fields = Object.fromEntries(new FormData(registerForm));
  fields.email = fields.email.trim();

  try {
    const response = await submitWithCsrf('/api/register', JSON.stringify(fields), 'application/json');
    if (response.status === 409) throw new Error('An account with this email already exists.');
    if (response.status === 400) throw new Error('Check your name and email and use a password with 8 to 128 characters.');
    if (!response.ok) throw new Error('We could not create your account. Please try again.');

    registerForm.reset();
    signInForm.reset();
    get('sign-in-email').value = fields.email;
    showSignIn('Account created. Sign in with your email and password.');
    signInForm.elements.password.focus();
  } catch (error) {
    showMessage('register-error', error instanceof TypeError ? 'Could not connect. Please try again.' : error.message);
  } finally {
    button.disabled = false;
    switchButton.disabled = false;
  }
});

// Sign-in form: signs in, then loads the dashboard.
signInForm.addEventListener('submit', async (event) => {
  event.preventDefault();
  const button = get('sign-in-button');
  const switchButton = get('show-register');
  button.disabled = true;
  switchButton.disabled = true;
  showMessage('sign-in-error');
  showMessage('sign-in-notice');

  try {
    // Spring Security expects sign-in as a normal form post.
    const fields = new URLSearchParams(new FormData(signInForm));
    const response = await submitWithCsrf('/api/login', fields);
    if (response.status === 401) throw new Error('Your email or password is incorrect.');
    if (response.status === 429) {
      // Too many failed attempts: the server says how long to wait.
      const problem = await response.json().catch(() => null);
      throw new Error(problem?.detail ?? 'Too many failed sign-in attempts. Please wait and try again.');
    }
    if (!response.ok) throw new Error('We could not sign you in. Please try again.');

    signInForm.reset();
    accountChanges?.postMessage(null);
    await loadAccount();
  } catch (error) {
    showMessage('sign-in-error', error instanceof TypeError ? 'Could not connect. Please try again.' : error.message);
  } finally {
    button.disabled = false;
    switchButton.disabled = false;
  }
});

// Sign out: ends the session and clears the page.
get('sign-out').addEventListener('click', async (event) => {
  const button = event.currentTarget;
  button.disabled = true;
  showMessage('sign-out-error');

  try {
    const response = await submitWithCsrf('/api/logout');
    if (!response.ok) throw new Error();

    accountLoad?.abort();
    clearDashboard();
    showSignIn('You have signed out.');
    accountChanges?.postMessage(null);
    get('sign-in-email').focus();
  } catch {
    showMessage('sign-out-error', 'We could not sign you out. Please try again.');
  } finally {
    button.disabled = false;
  }
});

// These two links switch between the sign-in and register panels.
get('show-register').addEventListener('click', () => {
  signInForm.reset();
  get('sign-in-panel').hidden = true;
  get('register-panel').hidden = false;
  showMessage('register-error');
  get('register-name').focus();
});

get('show-sign-in').addEventListener('click', () => {
  registerForm.reset();
  showSignIn();
  get('sign-in-email').focus();
});

// Try loading the account again after an error.
get('retry').addEventListener('click', loadAccount);


// UC2: Browse and select machines.

const reservationDate = get('reservation-date');
const reservationStart = get('reservation-start');
const reservationStartOccurrence = get('reservation-start-occurrence');
const reservationForm = get('reservation-form');
// Fallback prices, used only if the server does not send any.
const defaultReservationPricing = {
  currency: 'CAD',
  blockMinutes: 30,
  blockRatesCents: { WASHER: 500, DRYER: 300 },
  maxBlocks: 8
};
// The machine the customer picked, if any.
let selectedMachine = null;
// Prices and limits from the server.
let reservationPricing;

// UC10: Draws the machine cards. Used by filters and AI search.
function showMachines(machines) {
  const list = get('machine-list');
  list.replaceChildren();
  get('machine-empty').hidden = machines.length > 0;

  for (const machine of machines) {
    const card = document.createElement('div');
    card.className = 'machine-card';

    const title = document.createElement('h3');
    title.textContent = machine.name;

    const typeText = document.createElement('p');
    typeText.textContent = 'Type: ' + formatLabel(machine.type);

    const statusLabel = formatLabel(machine.status);
    const status = document.createElement('p');
    status.textContent = 'Status: ' + statusLabel;

    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'primary';

    // Only an available machine can be selected.
    const available = machine.status === 'AVAILABLE';
    button.disabled = !available;

    button.textContent = available ? 'Select' : statusLabel;

    // Selecting a machine opens the reservation form for it.
    button.addEventListener('click', () => {
      selectedMachine = machine;
      const heading = get('selected-machine');
      heading.textContent = 'Reserve ' + machine.name;
      get('reservation-form-panel').hidden = false;
      prepareReservationSchedule();
      heading.focus();

      showMessage('reservation-error');
      showMessage('reservation-success');
    });

    card.append(title, typeText, status, button);
    list.append(card);
  }
}

// Loads the machines using the type and availability filters.
async function loadMachines() {
  const list = get('machine-list');
  const type = get('machine-type').value;
  const availableOnly = get('available-only').checked;

  showMessage('machine-error');
  showMessage('ai-error');
  showMessage('ai-summary');
  selectedMachine = null;
  get('reservation-form-panel').hidden = true;
  get('reservation-form').reset();
  showMessage('reservation-error');
  showMessage('reservation-success');
  get('machine-loading').hidden = false;
  get('machine-empty').hidden = true;
  list.replaceChildren();

  // Add only the filters the customer chose.
  const params = new URLSearchParams();

  if (type) {
    params.set('type', type);
  }

  if (availableOnly) {
    params.set('availableOnly', 'true');
  }

  try {
    const response = await apiFetch(
      '/api/machines?' + params.toString(),
      { cache: 'no-store' }
    );

    if (!response.ok) {
      throw new Error('Could not load machines.');
    }

    showMachines(await response.json());
  } catch (error) {
    showMessage('machine-error', error.message);
  } finally {
    get('machine-loading').hidden = true;
  }
}

// Reload the list whenever a filter changes.
get('machine-type').addEventListener(
  'change',
  loadMachines
);

get('available-only').addEventListener(
  'change',
  loadMachines
);

// UC10: search for machines described in English.
get('ai-search-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  const button = get('ai-search-button');
  const query = get('ai-query').value.trim();
  if (!query) return;

  showMessage('ai-error');
  showMessage('ai-summary');
  showMessage('machine-error');
  button.disabled = true;

  try {
    const response = await submitWithCsrf('/api/ai/search', JSON.stringify({ query }), 'application/json');
    if (!response.ok) {
      // The server explains the problem, for example when the AI service is down.
      const problem = await response.json().catch(() => ({}));
      throw new Error(problem.detail || 'AI search failed. Please try again or use the filters.');
    }
    const result = await response.json();

    // Showing new results closes any machine that was being reserved.
    selectedMachine = null;
    get('reservation-form-panel').hidden = true;
    get('reservation-form').reset();
    showMachines(result.machines);

    // Tell the customer what the AI understood.
    const understood = [result.type ? formatLabel(result.type).toLowerCase() + 's' : 'any machine type'];
    if (result.statuses.length) understood.push('status: ' + result.statuses.map(formatLabel).join(' or '));
    setMessage(get('ai-summary'), 'AI search showed: ' + understood.join(', ') + '.');
  } catch (error) {
    showMessage('ai-error', error instanceof TypeError ? 'Could not connect. Please try again.' : error.message);
  } finally {
    button.disabled = false;
  }
});

/* UC3: Create a machine reservation. */

// How many 30-minute blocks the chosen duration is.
function selectedReservationBlocks() {
  const minutes = Number(reservationForm.elements.durationMinutes.value);
  return minutes / reservationPricing.blockMinutes;
}

// A date as YYYY-MM-DDTHH:MM in the user's own time zone.
function localDateTimeValue(date) {
  return new Date(date.getTime() - date.getTimezoneOffset() * 60_000).toISOString().slice(0, 16);
}

// Just the date part of that.
function localDateValue(date) {
  return localDateTimeValue(date).slice(0, 10);
}

// Sets the earliest date to today and fills in a default date.
function prepareReservationSchedule() {
  const now = Date.now();
  reservationDate.min = localDateValue(new Date(now));
  if (!reservationDate.value || reservationDate.value < reservationDate.min) {
    const nextMinute = new Date((Math.floor(now / 60_000) + 1) * 60_000);
    reservationDate.value = localDateValue(nextMinute);
  }
  updateReservationSummary();
}

// The chosen start time as a Date. Usually one, but two when a clock change repeats that local time.
function reservationStartTimes() {
  const localStart = `${reservationDate.value}T${reservationStart.value}`;
  const start = new Date(localStart);
  // A nonexistent local time can be shifted forward by the Date constructor.
  if (!Number.isFinite(start.getTime()) || localDateTimeValue(start) !== localStart) return [];

  // A backward clock change can give the same local time two UTC offsets.
  const followingDay = new Date(start);
  followingDay.setDate(followingDay.getDate() + 1);
  const offsetChange = followingDay.getTimezoneOffset() - start.getTimezoneOffset();
  if (offsetChange > 0) {
    const laterStart = new Date(start.getTime() + offsetChange * 60_000);
    if (localDateTimeValue(laterStart) === localStart) return [start, laterStart];
  }
  return [start];
}

// End time = start time + number of blocks x block length.
function reservationEndTime(start, blocks) {
  return new Date(start.getTime() + blocks * reservationPricing.blockMinutes * 60_000);
}

// Updates the end time, the price per block and the total when the form changes.
function updateReservationSummary() {
  if (!selectedMachine) return;
  const { currency, blockMinutes, blockRatesCents } = reservationPricing;
  // The price per block depends on the machine type.
  const rate = blockRatesCents[selectedMachine.type];
  const blockPrice = formatPaymentAmount({ amountCents: rate, currency });
  const blocks = selectedReservationBlocks();
  const [firstStart, laterStart] = reservationStartTimes();
  get('reservation-start-occurrence-field').hidden = !laterStart;
  if (!laterStart) reservationStartOccurrence.value = 'first';
  const start = reservationStartOccurrence.value === 'second' ? laterStart : firstStart;
  // Work out the end time to show. A dash means there is no valid start time yet.
  let endLabel = '—';
  if (start && start > new Date() && blocks > 0) {
    const end = reservationEndTime(start, blocks);
    const endFormat = { hour: 'numeric', minute: '2-digit' };
    if (localDateValue(end) !== localDateValue(start)) {
      endFormat.month = 'short';
      endFormat.day = 'numeric';
    }
    if (start.getTimezoneOffset() !== end.getTimezoneOffset()) {
      endFormat.timeZoneName = 'short';
    }
    endLabel = end.toLocaleString(undefined, endFormat);
  }
  // Show the end time, the price per block and the total.
  get('reservation-end').value = endLabel;
  get('reservation-summary').textContent = `${blockPrice} per ${blockMinutes} min`;
  get('reservation-total').textContent = formatPaymentAmount({ amountCents: blocks * rate, currency });
}

// Recalculate the summary whenever the date, start time or duration changes.
reservationDate.addEventListener('input', updateReservationSummary);
reservationStart.addEventListener('input', updateReservationSummary);
reservationStartOccurrence.addEventListener('change', updateReservationSummary);
get('reservation-duration').addEventListener('change', updateReservationSummary);

// Reserve button: checks the form, then sends the booking and payment to the server.
reservationForm.addEventListener('submit', async (event) => {
  event.preventDefault();

  if (!selectedMachine) {
    showMessage('reservation-error', 'Please select a machine first.');
    return;
  }

  const button = get('reserve-button');
  if (button.disabled) return;

  showMessage('reservation-error');
  showMessage('reservation-success');

  // Work out the start time and check that it is in the future.
  const [firstStart, laterStart] = reservationStartTimes();
  const start = reservationStartOccurrence.value === 'second' ? laterStart : firstStart;
  if (!start || start <= new Date()) {
    updateReservationSummary();
    showMessage('reservation-error', 'Choose a valid future start time.');
    return;
  }

  // The length must be between 1 and 8 blocks.
  const blocks = selectedReservationBlocks();
  if (!Number.isInteger(blocks) || blocks < 1 || blocks > reservationPricing.maxBlocks) {
    showMessage('reservation-error', 'Choose a duration of 30 minutes to four hours.');
    return;
  }

  // The four test card fields must be filled in, but their values are never sent.
  const dummyFields = get('reservation-form').querySelectorAll('.test-card input');
  const blankField = Array.from(dummyFields).find((field) => !field.value.trim());
  if (blankField) {
    showMessage('reservation-error', 'Complete all four payment fields.');
    blankField.focus();
    return;
  }

  // The text fields stay in the browser. Only a fixed test method goes to the server.
  const reservation = {
    machineId: selectedMachine.id,
    startsAt: start.toISOString(),
    endsAt: reservationEndTime(start, blocks).toISOString(),
    testPaymentMethod: get('test-payment-decline').checked ? 'pm_card_visa_chargeDeclined' : 'pm_card_visa'
  };

  button.disabled = true;
  try {
    const response = await submitWithCsrf(
      '/api/reservations',
      JSON.stringify(reservation),
      'application/json'
    );

    // Turn each error status into a clear message for the customer.
    if (response.status === 402) {
      throw new Error('Payment declined. Please try again.');
    }

    if (response.status === 503) {
      throw new Error('Stripe test payments are unavailable. Check the server’s test key.');
    }

    if (response.status === 502) {
      throw new Error('Stripe did not confirm the test payment. Please try again.');
    }

    if (response.status === 404 || response.status === 409) {
      throw new Error('This machine is unavailable or already reserved for the selected time.');
    }

    if (response.status === 400) {
      throw new Error('Please check your reservation details.');
    }

    if (!response.ok) {
      throw new Error('Could not create reservation.');
    }

    showMessage(
      'reservation-success',
      'Payment accepted. Your reservation is confirmed.'
    );

    get('reservation-form').reset();
    if (selectedMachine) prepareReservationSchedule();

    // Reload the reservations and notifications so the new booking shows up.
    await reloadReservations();

    loadNotifications();

  } catch (error) {
    showMessage(
      'reservation-error',
      error.message || 'Could not create reservation.'
    );
  } finally {
    button.disabled = false;
  }
});

// Another tab signed in or out, so reload this tab's account.
accountChanges?.addEventListener('message', () => {
  clearDashboard();
  loadAccount();
});
// Check the session when the page opens.
loadAccount();
