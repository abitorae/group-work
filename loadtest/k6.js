// k6 load test for the class-time burst profile (roadmap item 16).
//
// Profile: ramp 0 -> 100 VUs (1 min), 100 -> 500 VUs (2 min), hold 500 VUs
// (5 min), ramp down (1 min). Every VU logs in once, then loops
// GET /home.html with randomized catalogue parameters plus occasional
// POST /loan and POST /event actions that carry the session CSRF token.
//
// The point is the maxTotal=25 JNDI pool: at ~1500 req/s the pool either keeps
// up or saturates. When it saturates, maxWaitMillis=5000 makes a checkout
// fail after five seconds; the script separately measures that a 5xx is fast
// (< 6 s) rather than hanging.
//
// Run:
//   docker compose -f docker-compose.yml -f docker-compose.loadtest.yml \
//       run --rm k6
// or, against an already-running app:
//   BASE_URL=http://localhost:8080 k6 run loadtest/k6.js
//
// Environment:
//   BASE_URL     app base URL (default http://localhost:8080)
//   READERS      warm-up reader accounts to create/login with (default 25)
//   PREAUTH      "0" makes every VU log in itself (default: setup logs in once
//                per reader and VUs adopt the session cookie)
//   STRICT_5XX   "1" turns the 5xx threshold into rate==0 (default rate<0.01)

import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate } from 'k6/metrics';

const BASE = (__ENV.BASE_URL || 'http://localhost:8080').replace(/\/+$/, '');
const READERS = parseInt(__ENV.READERS || '25', 10);
const PASSWORD = __ENV.READER_PASSWORD || 'Lt-Secret-2026!';
// Default: setup logs each reader in once (paced under the per-IP limiter) and
// VUs adopt that session cookie. PREAUTH=0 makes every VU log in itself, which
// only works when k6 runs from distinct source IPs (or the limiter is off).
const PREAUTH = __ENV.PREAUTH !== '0';

const READ_QUERIES = ['', '', 'history', 'science', 'java', 'library', 'novel', 'database', 'poetry'];
const GENRES = ['', '', 'fiction', 'science', 'history', 'technology', 'art'];
const PAGES = [1, 1, 1, 2, 3];

// Custom metrics: a 5xx is a server error, and a 5xx that took longer than the
// pool's maxWaitMillis is a "hang" (the failure mode we are hunting).
const serverErrors = new Rate('server_errors');
const slowServerErrors = new Rate('slow_server_errors');
const loginFailures = new Counter('login_failures');

const serverCorridor = __ENV.STRICT_5XX === '1' ? ['rate==0'] : ['rate<0.01'];

export const options = {
  discardResponseBodies: false,
  // Reader warm-up is paced under the per-IP rate limiter; allow more than the
  // default 60 s when READERS is large.
  setupTimeout: '5m',
  scenarios: {
    class_time_burst: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { duration: '1m', target: 100 },
        { duration: '2m', target: 500 },
        { duration: '5m', target: 500 },
        { duration: '1m', target: 0 },
      ],
      gracefulRampDown: '30s',
    },
  },
  thresholds: {
    'http_req_duration{kind:home_read}': ['p(95)<500'],
    'http_req_duration{kind:book_read}': ['p(95)<500'],
    http_req_failed: ['rate<0.01'],
    server_errors: serverCorridor,
    slow_server_errors: ['rate==0'],
    checks: ['rate>0.99'],
  },
};

function extractCsrf(html) {
  const match = /name="csrf" value="([^"]+)"/.exec(html || '');
  return match ? match[1] : null;
}

function extract(name, html) {
  const re = new RegExp('name="' + name + '" value="(\\d+)"');
  const match = re.exec(html || '');
  return match ? match[1] : null;
}

function firstMatch(list) {
  return list[Math.floor(Math.random() * list.length)];
}

// Login with the per-IP token bucket in mind: RateLimitFilter allows a burst
// of 10 then refills 1 token/second. 500 VUs starting together would exhaust
// it, so a 429 is retried with a sleep longer than the refill interval.
// Returns the JSESSIONID on success, or null.
function login(account) {
  let page = http.get(`${BASE}/index.html`, { tags: { kind: 'auth' } });
  let csrf = extractCsrf(page.body);
  if (!csrf) {
    return null;
  }
  for (let attempt = 0; attempt < 8; attempt++) {
    const res = http.post(
      `${BASE}/login`,
      { username: account.username, password: account.password, csrf: csrf },
      { redirects: 0, tags: { kind: 'auth' } },
    );
    if (res.status === 302 && String(res.headers.Location || '').indexOf('/home.html') >= 0) {
      const cookies = http.cookieJar().cookiesForURL(BASE);
      const raw = cookies['JSESSIONID'];
      // k6 returns an array of values per cookie name; tolerate a plain string.
      const value = Array.isArray(raw) ? raw[0] : raw;
      return value || null;
    }
    if (res.status !== 429) {
      return null;
    }
    // 429: a token bucket shared by every VU in this container (same source
    // IP). Waiting > 1 s guarantees a refill unless other VUs take it first.
    sleep(1.2);
    page = http.get(`${BASE}/index.html`, { tags: { kind: 'auth' } });
    csrf = extractCsrf(page.body);
    if (!csrf) {
      return null;
    }
  }
  return null;
}

// Warm-up: create the reader pool once, sequentially. The explicit sleep
// keeps setup inside the 10-burst/1-per-second rate limit for a single source
// IP; run k6 from several source IPs (or over a longer ramp) to skip it.
// Re-running against the same database is safe: a duplicate username (302 to
// /register.html?error=dup) is treated as "account already exists".
export function setup() {
  // Fail fast if the app is not up / the database is not ready. /healthz is
  // the liveness probe (no DB access); /readyz runs SELECT 1 through the pool.
  const health = http.get(`${BASE}/healthz`, { tags: { kind: 'probe' } });
  if (health.status !== 200) {
    throw new Error(`/healthz returned ${health.status}; is the app running at ${BASE}?`);
  }
  const ready = http.get(`${BASE}/readyz`, { tags: { kind: 'probe' } });
  if (ready.status !== 200) {
    throw new Error(`/readyz returned ${ready.status}; the database/pool is not ready`);
  }

  const readers = [];
  let failures = 0;
  for (let i = 0; i < READERS; i++) {
    if (i >= 10) {
      sleep(1.1);
    }
    const username = `loadtest_${i + 1}`;
    const page = http.get(`${BASE}/register.html`, { tags: { kind: 'auth' } });
    const csrf = extractCsrf(page.body);
    if (!csrf) {
      failures++;
      continue;
    }
    const res = http.post(
      `${BASE}/register`,
      {
        username: username,
        password: PASSWORD,
        confirm_password: PASSWORD,
        csrf: csrf,
      },
      { redirects: 0, tags: { kind: 'auth' } },
    );
    const location = String(res.headers.Location || '');
    if (res.status === 302 && (location.indexOf('registered=1') >= 0 || location.indexOf('error=dup') >= 0)) {
      // Log in once here while the setup VU has a private cookie jar, and
      // capture the session for the VUs. Paced so the per-IP limiter (10
      // burst + 1/s) is never tripped.
      sleep(1.1);
      const session = login({ username: username, password: PASSWORD });
      readers.push({ username: username, password: PASSWORD, session: session || '' });
    } else {
      failures++;
    }
  }
  return { readers: readers, failures: failures };
}

// Per-VU session state. k6 gives each VU its own JS runtime and cookie jar, so
// one login per VU is enough; cookies carry the JSESSIONID automatically.
const state = { loggedIn: false, failed: false };

export default function (data) {
  const readers = data.readers;
  if (!readers || readers.length === 0) {
    loginFailures.add(1);
    sleep(1);
    return;
  }
  const account = readers[(__VU - 1) % readers.length];

  if (!state.loggedIn) {
    if (state.failed) {
      sleep(1);
      return;
    }
    if (PREAUTH && account.session) {
      // Adopt the session created during setup. This is the load profile that
      // avoids making 500 VUs fight over the 10-burst/1-per-second per-IP
      // limiter on /login.
      http.cookieJar().set(BASE, 'JSESSIONID', account.session);
      state.loggedIn = true;
    } else if (!login(account)) {
      state.failed = true;
      loginFailures.add(1);
      sleep(1);
      return;
    } else {
      state.loggedIn = true;
    }
  }

  const q = encodeURIComponent(firstMatch(READ_QUERIES));
  const genre = encodeURIComponent(firstMatch(GENRES));
  const page = firstMatch(PAGES);
  const availableOnly = Math.random() < 0.5 ? '1' : '0';
  const home = http.get(
    `${BASE}/home.html?q=${q}&genre=${genre}&available_only=${availableOnly}&page=${page}`,
    { tags: { kind: 'home_read' } },
  );

  // A redirect to the login page means the session was invalidated; log in
  // again on the next iteration.
  if (home.url.indexOf('/index.html') >= 0) {
    state.loggedIn = false;
    // Drop a stale pre-authenticated session so the next iteration logs in.
    account.session = '';
    track(home);
    sleep(0.5);
    return;
  }
  check(home, { 'home 200': (r) => r.status === 200 });
  track(home);

  if (home.status !== 200) {
    sleep(Math.random() * 0.3 + 0.1);
    return;
  }

  const csrf = extractCsrf(home.body);

  // Small mix of state-changing reads/writes (CSRF token comes from the page).
  if (csrf && Math.random() < 0.05) {
    const bookId = extract('book_id', home.body);
    if (bookId) {
      const book = http.get(`${BASE}/book?id=${bookId}`, { tags: { kind: 'book_read' } });
      check(book, { 'book 200': (r) => r.status === 200 });
      track(book);
    }
  }

  if (csrf && Math.random() < 0.03) {
    const bookId = extract('book_id', home.body);
    if (bookId) {
      const res = http.post(
        `${BASE}/loan`,
        { action: 'checkout', book_id: bookId, csrf: csrf },
        { redirects: 0, tags: { kind: 'loan_post' } },
      );
      check(res, { 'loan post answered': (r) => r.status < 500 });
      track(res);
    }
  }

  if (csrf && Math.random() < 0.02) {
    const eventId = extract('event_id', home.body);
    if (eventId) {
      const res = http.post(
        `${BASE}/event`,
        { action: 'rsvp', event_id: eventId, csrf: csrf },
        { redirects: 0, tags: { kind: 'event_post' } },
      );
      check(res, { 'event post answered': (r) => r.status < 500 });
      track(res);
    }
  }

  sleep(Math.random() * 0.4 + 0.1);
}

function track(res) {
  const failed = res.status >= 500;
  serverErrors.add(failed ? 1 : 0);
  // maxWaitMillis=5000: a 5xx slower than that means the pool wait itself
  // hung instead of failing fast.
  slowServerErrors.add(failed && res.timings.duration > 6000 ? 1 : 0);
}
