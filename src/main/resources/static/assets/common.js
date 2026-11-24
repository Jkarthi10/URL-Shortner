// Shared by every page: API calls (with the CSRF token), the session-aware nav bar, and small UI helpers.
// Server data is only ever written with textContent / properties, never innerHTML.

export const $ = (selector, root = document) => root.querySelector(selector);

/** createElement + properties + children, e.g. el('a', { href: '/', textContent: 'Home' }). */
export function el(tag, properties = {}, ...children) {
  const node = Object.assign(document.createElement(tag), properties);
  node.append(...children);
  return node;
}

// ---------------------------------------------------------------------------------------------
// Session and API
// ---------------------------------------------------------------------------------------------

let csrfToken = null;
let sessionPromise = null;

/** { authenticated, user: { id, email, role }, csrfToken }. Cached for the page's lifetime. */
export function getSession() {
  if (!sessionPromise) {
    sessionPromise = fetch('/api/v1/auth/session', { headers: { Accept: 'application/json' } })
      .then((response) => (response.ok ? response.json() : { authenticated: false }))
      .catch(() => ({ authenticated: false }))
      .then((session) => {
        csrfToken = session.csrfToken ?? null;
        return session;
      });
  }
  return sessionPromise;
}

/** Called after log-in / sign-up / log-out with the server's new session state. */
export function setSession(session) {
  csrfToken = session.csrfToken ?? null;
  sessionPromise = Promise.resolve(session);
}

export class NetworkError extends Error {}

/**
 * fetch() wrapper for the JSON API. Changes (non-GET) carry the X-CSRF-TOKEN header whenever the user
 * is signed in. Returns { ok, status, data, headers }; throws NetworkError only if the server is unreachable.
 */
export async function api(method, path, body) {
  const headers = { Accept: 'application/json' };
  if (method !== 'GET') {
    await getSession();
    if (csrfToken) headers['X-CSRF-TOKEN'] = csrfToken;
  }
  if (body !== undefined) headers['Content-Type'] = 'application/json';

  let response;
  try {
    response = await fetch(path, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw new NetworkError("Couldn't reach the server. Check your connection and try again.");
  }
  return { ok: response.ok, status: response.status, data: await readJson(response), headers: response.headers };
}

async function readJson(response) {
  const text = await response.text();
  if (!text) return null;
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

/** Human-readable message from an RFC 9457 problem response. */
export function problemMessage(result) {
  if (result.status === 429) {
    const seconds = Number(result.headers.get('Retry-After')) || 5;
    return `Too many attempts. Try again in ${seconds} second${seconds === 1 ? '' : 's'}.`;
  }
  return result.data?.detail ?? `Something went wrong (HTTP ${result.status}).`;
}

// ---------------------------------------------------------------------------------------------
// Header navigation
// ---------------------------------------------------------------------------------------------

export async function renderNav() {
  const nav = $('#site-nav');
  if (!nav) return;
  const session = await getSession();
  if (session.authenticated) {
    const logOutButton = el('button', { type: 'button', className: 'btn-text', textContent: 'Log out' });
    logOutButton.addEventListener('click', logOut);
    nav.replaceChildren(
      el('a', { href: '/account.html', className: 'nav-link', textContent: 'My links' }),
      el('span', { className: 'nav-user', textContent: session.user.email, title: session.user.email }),
      logOutButton,
    );
  } else {
    nav.replaceChildren(
      el('a', { href: '/login.html', className: 'nav-link', textContent: 'Log in' }),
      el('a', { href: '/login.html#signup', className: 'btn btn-primary btn-sm', textContent: 'Sign up' }),
    );
  }
}

export async function logOut() {
  try {
    await api('POST', '/api/v1/auth/logout');
  } finally {
    setSession({ authenticated: false });
    location.assign('/');
  }
}

// ---------------------------------------------------------------------------------------------
// Toast + clipboard
// ---------------------------------------------------------------------------------------------

let toastTimer = null;

export function toast(message) {
  let node = $('#toast');
  if (!node) {
    node = el('div', { id: 'toast', className: 'toast', role: 'status' });
    node.setAttribute('aria-live', 'polite');
    document.body.append(node);
  }
  node.textContent = message;
  node.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { node.hidden = true; }, 1800);
}

export async function copyToClipboard(text, button) {
  if (!text) return;
  let copied = false;
  // The async Clipboard API needs a secure context (HTTPS or localhost).
  if (navigator.clipboard && window.isSecureContext) {
    try {
      await navigator.clipboard.writeText(text);
      copied = true;
    } catch {
      // fall back below
    }
  }
  if (!copied) copied = legacyCopy(text);

  if (copied) {
    if (button) {
      const label = button.textContent;
      button.textContent = 'Copied';
      button.classList.add('copied');
      setTimeout(() => {
        button.textContent = label === 'Copied' ? 'Copy' : label;
        button.classList.remove('copied');
      }, 1500);
    }
    toast('Copied to clipboard');
  } else {
    toast('Copy failed. Select the text and press Ctrl+C.');
  }
}

function legacyCopy(text) {
  const area = document.createElement('textarea');
  area.value = text;
  area.setAttribute('readonly', '');
  area.style.position = 'fixed';
  area.style.opacity = '0';
  document.body.append(area);
  area.select();
  let copied = false;
  try {
    copied = document.execCommand('copy');
  } catch {
    copied = false;
  }
  area.remove();
  return copied;
}

// ---------------------------------------------------------------------------------------------
// Formatting
// ---------------------------------------------------------------------------------------------

/** Only ever link to http(s) URLs. */
export function safeHref(url) {
  try {
    const parsed = new URL(url, location.href);
    return parsed.protocol === 'http:' || parsed.protocol === 'https:' ? parsed.href : '#';
  } catch {
    return '#';
  }
}

export function displayUrl(url) {
  return String(url).replace(/^https?:\/\//, '');
}

export function capitalize(text) {
  return text.charAt(0).toUpperCase() + text.slice(1);
}

const relativeFormat = new Intl.RelativeTimeFormat(undefined, { numeric: 'auto' });
const RELATIVE_UNITS = [
  ['year', 31_536_000],
  ['month', 2_592_000],
  ['week', 604_800],
  ['day', 86_400],
  ['hour', 3_600],
  ['minute', 60],
];

export function relativeTime(iso) {
  const seconds = Math.round((new Date(iso).getTime() - Date.now()) / 1000);
  for (const [unit, size] of RELATIVE_UNITS) {
    if (Math.abs(seconds) >= size) return relativeFormat.format(Math.round(seconds / size), unit);
  }
  return relativeFormat.format(seconds, 'second');
}

export function formatDate(iso) {
  return new Date(iso).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
}

export function toLocalInputValue(date) {
  const pad = (n) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
    + `T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

/** Two-click confirmation for destructive buttons: first click arms, second click (within 4s) confirms. */
export function confirmClick(button, confirmLabel, action) {
  button.addEventListener('click', async () => {
    if (button.dataset.armed !== 'true') {
      const original = button.textContent;
      button.dataset.armed = 'true';
      button.dataset.original = original;
      button.textContent = confirmLabel;
      button.classList.add('armed');
      setTimeout(() => {
        if (button.dataset.armed === 'true') {
          button.dataset.armed = 'false';
          button.textContent = original;
          button.classList.remove('armed');
        }
      }, 4000);
      return;
    }
    button.dataset.armed = 'false';
    button.classList.remove('armed');
    button.textContent = button.dataset.original;
    await action();
  });
}
