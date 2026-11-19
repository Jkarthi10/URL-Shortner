// URL Shortener web UI.
// Plain JavaScript with no build step. It talks to the REST API on the same origin, and all
// server data is written with textContent (never innerHTML), so link data can't inject markup.

const API_URL = '/api/v1/urls';
const RECENT_KEY = 'url-shortener.recent';
const MAX_RECENT = 10;
const ALIAS_PATTERN = /^[A-Za-z0-9_-]{3,32}$/;

const $ = (selector) => document.querySelector(selector);

const ui = {
  form: $('#shorten-form'),
  longUrl: $('#longUrl'),
  alias: $('#customAlias'),
  aliasPrefix: $('#alias-prefix'),
  options: $('#options'),
  expiry: $('#expiry'),
  expiresAt: $('#expiresAt'),
  expiryHint: $('#expiry-hint'),
  submit: $('#submit-btn'),
  alert: $('#form-alert'),
  quota: $('#quota'),
  result: $('#result'),
  resultLink: $('#result-link'),
  resultLong: $('#result-long'),
  resultType: $('#result-type'),
  resultExpiry: $('#result-expiry'),
  copyButton: $('#copy-btn'),
  recent: $('#recent'),
  recentList: $('#recent-list'),
  clearRecent: $('#clear-recent'),
  toast: $('#toast'),
};

/** API field name -> input element, used to show validation errors next to the right input. */
const FIELDS = {
  longUrl: ui.longUrl,
  customAlias: ui.alias,
  expiresAt: ui.expiresAt,
};

let cooldownTimer = null;
let toastTimer = null;

class FieldError extends Error {
  constructor(field, message) {
    super(message);
    this.field = field;
  }
}

// ---------------------------------------------------------------------------------------------
// Setup
// ---------------------------------------------------------------------------------------------

function init() {
  ui.aliasPrefix.textContent = `${location.host}/`;

  ui.form.addEventListener('submit', onSubmit);
  ui.form.addEventListener('input', (event) => clearFieldError(event.target.name));
  ui.form.addEventListener('change', (event) => {
    if (event.target.name === 'redirectType' || event.target === ui.expiry) {
      syncExpiryControls();
    }
  });
  ui.copyButton.addEventListener('click', () => copyToClipboard(ui.copyButton.dataset.url, ui.copyButton));
  ui.recentList.addEventListener('click', (event) => {
    const button = event.target.closest('button[data-url]');
    if (button) copyToClipboard(button.dataset.url, button);
  });
  ui.clearRecent.addEventListener('click', () => {
    saveRecent([]);
    renderRecent();
  });

  syncExpiryControls();
  renderRecent();
  setInterval(renderRecent, 60_000); // keep "expires in ..." labels current
}

/** Permanent (301) links can't expire, so the expiry picker is disabled for them. */
function syncExpiryControls() {
  const permanent = selectedRedirectType() === 'PERMANENT';
  if (permanent) ui.expiry.value = 'never';
  ui.expiry.disabled = permanent;
  ui.expiryHint.hidden = !permanent;

  const custom = ui.expiry.value === 'custom';
  ui.expiresAt.hidden = !custom;
  if (custom) {
    ui.expiresAt.min = toLocalInputValue(new Date(Date.now() + 60_000));
    if (!ui.expiresAt.value) ui.expiresAt.value = toLocalInputValue(new Date(Date.now() + 86_400_000));
  }
  clearFieldError('expiresAt');
}

// ---------------------------------------------------------------------------------------------
// Creating a link
// ---------------------------------------------------------------------------------------------

async function onSubmit(event) {
  event.preventDefault();
  if (cooldownTimer) return;
  clearAllErrors();

  let payload;
  try {
    payload = buildPayload();
  } catch (error) {
    if (error instanceof FieldError) {
      showFieldError(error.field, error.message);
      return;
    }
    throw error;
  }

  setLoading(true);
  let response;
  let body;
  try {
    response = await fetch(API_URL, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
      body: JSON.stringify(payload),
    });
    body = await readJson(response);
  } catch {
    showAlert("Couldn't reach the server. Check that it's running, then try again.");
    return;
  } finally {
    setLoading(false);
  }

  showQuota(response);
  if (response.ok) {
    showResult(body);
    addRecent(body);
    ui.longUrl.value = '';
    ui.alias.value = '';
  } else {
    handleApiError(response, body);
  }
}

function buildPayload() {
  let longUrl = ui.longUrl.value.trim();
  if (!longUrl) throw new FieldError('longUrl', 'Paste a link to shorten.');
  if (!longUrl.includes('://')) {
    longUrl = `https://${longUrl}`; // "example.com/page" is almost always meant as https
    ui.longUrl.value = longUrl;
  }

  const payload = { longUrl, redirectType: selectedRedirectType() };

  const alias = ui.alias.value.trim();
  if (alias) {
    if (!ALIAS_PATTERN.test(alias)) {
      throw new FieldError('customAlias', 'Use 3–32 letters, numbers, hyphens or underscores.');
    }
    payload.customAlias = alias;
  }

  const expiresAt = selectedExpiry();
  if (expiresAt) payload.expiresAt = expiresAt;

  return payload;
}

function selectedRedirectType() {
  return ui.form.elements.redirectType.value;
}

function selectedExpiry() {
  const choice = ui.expiry.value;
  if (ui.expiry.disabled || choice === 'never') return null;

  if (choice === 'custom') {
    if (!ui.expiresAt.value) throw new FieldError('expiresAt', 'Pick a date and time.');
    const date = new Date(ui.expiresAt.value); // datetime-local is interpreted in local time
    if (Number.isNaN(date.getTime()) || date <= new Date()) {
      throw new FieldError('expiresAt', 'Pick a time in the future.');
    }
    return date.toISOString();
  }
  return new Date(Date.now() + Number(choice) * 1000).toISOString();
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

/** Turns an RFC 9457 problem response into messages next to the right fields. */
function handleApiError(response, body) {
  if (response.status === 429) {
    startCooldown(Number(response.headers.get('Retry-After')) || 5);
    return;
  }

  const detail = body?.detail ?? `Something went wrong (HTTP ${response.status}).`;

  if (body?.errors && typeof body.errors === 'object') {
    let shown = false;
    for (const [field, message] of Object.entries(body.errors)) {
      shown = showFieldError(field, capitalize(String(message))) || shown;
    }
    if (shown) return;
  }

  if (response.status === 409 && showFieldError('customAlias', detail)) return;

  if (response.status === 400) {
    const field = detail.startsWith('longUrl') ? 'longUrl'
      : detail.startsWith('customAlias') ? 'customAlias'
      : /expir/i.test(detail) ? 'expiresAt'
      : null;
    if (field && showFieldError(field, humanize(detail))) return;
  }

  showAlert(detail);
}

/** 429: count down the Retry-After seconds and keep the button disabled until then. */
function startCooldown(seconds) {
  let remaining = Math.max(1, Math.ceil(seconds));
  const render = () => showAlert(`You're creating links too quickly. Try again in ${remaining}s.`, 'warning');

  clearInterval(cooldownTimer);
  render();
  ui.submit.disabled = true;
  cooldownTimer = setInterval(() => {
    remaining -= 1;
    if (remaining > 0) {
      render();
      return;
    }
    clearInterval(cooldownTimer);
    cooldownTimer = null;
    ui.submit.disabled = false;
    hideAlert();
  }, 1000);
}

/** Shows the token bucket state from the X-RateLimit-* headers. */
function showQuota(response) {
  const limit = Number(response.headers.get('X-RateLimit-Limit'));
  const remaining = Number(response.headers.get('X-RateLimit-Remaining'));
  if (!limit || Number.isNaN(remaining)) return;

  ui.quota.textContent = remaining > 0
    ? `Rate limit: ${remaining} of ${limit} links left right now. It refills over time.`
    : 'Rate limit reached. It refills over time.';
  ui.quota.classList.toggle('low', remaining <= Math.ceil(limit * 0.2));
  ui.quota.hidden = false;
}

// ---------------------------------------------------------------------------------------------
// Rendering
// ---------------------------------------------------------------------------------------------

function showResult(link) {
  ui.resultLink.href = safeHref(link.shortUrl);
  ui.resultLink.textContent = displayUrl(link.shortUrl);
  ui.resultLong.textContent = link.longUrl;
  ui.resultLong.title = link.longUrl;
  ui.resultType.textContent = link.redirectStatus === 301 ? '301 Permanent' : '302 Temporary';
  ui.resultExpiry.textContent = link.expiresAt
    ? `${formatDate(link.expiresAt)} (${relativeTime(link.expiresAt)})`
    : 'Never';

  ui.copyButton.dataset.url = link.shortUrl;
  resetCopyButton(ui.copyButton);
  ui.result.hidden = false;
  ui.result.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
}

function renderRecent() {
  const entries = loadRecent();
  ui.recent.hidden = entries.length === 0;
  ui.recentList.replaceChildren(...entries.map(renderRecentItem));
}

function renderRecentItem(entry) {
  const expired = Boolean(entry.expiresAt) && new Date(entry.expiresAt) <= new Date();
  const item = el('li', { className: expired ? 'recent-item is-expired' : 'recent-item' });

  const main = el('div', { className: 'recent-main' });
  main.append(
    el('a', {
      href: safeHref(entry.shortUrl),
      target: '_blank',
      rel: 'noopener noreferrer',
      textContent: displayUrl(entry.shortUrl),
    }),
    el('span', { className: 'long', textContent: entry.longUrl, title: entry.longUrl }),
  );

  const side = el('div', { className: 'recent-side' });
  if (entry.expiresAt) {
    side.append(el('span', {
      className: expired ? 'badge badge-danger' : 'badge badge-warn',
      textContent: expired ? 'Expired' : `Expires ${relativeTime(entry.expiresAt)}`,
    }));
  }
  side.append(el('span', {
    className: 'badge',
    textContent: String(entry.redirectStatus === 301 ? 301 : 302),
    title: entry.redirectStatus === 301 ? 'Permanent redirect' : 'Temporary redirect',
  }));
  const copy = el('button', { type: 'button', className: 'btn btn-secondary btn-sm', textContent: 'Copy' });
  copy.dataset.url = entry.shortUrl;
  copy.setAttribute('aria-label', `Copy ${displayUrl(entry.shortUrl)}`);
  side.append(copy);

  item.append(main, side);
  return item;
}

function showFieldError(field, message) {
  const errorElement = document.getElementById(`${field}-error`);
  if (!errorElement) return false;

  errorElement.textContent = message;
  errorElement.hidden = false;
  if (field !== 'longUrl') ui.options.open = true;

  const input = FIELDS[field];
  const target = input && !input.hidden ? input : field === 'expiresAt' ? ui.expiry : null;
  if (target) {
    target.setAttribute('aria-invalid', 'true');
    target.focus();
  }
  return true;
}

function clearFieldError(field) {
  if (field === 'expiry') field = 'expiresAt';
  const errorElement = document.getElementById(`${field}-error`);
  if (!errorElement) return;
  errorElement.hidden = true;
  errorElement.textContent = '';
  FIELDS[field]?.removeAttribute('aria-invalid');
  if (field === 'expiresAt') ui.expiry.removeAttribute('aria-invalid');
}

function clearAllErrors() {
  Object.keys(FIELDS).forEach(clearFieldError);
  if (!cooldownTimer) hideAlert();
}

function showAlert(message, kind = 'error') {
  ui.alert.textContent = message;
  ui.alert.classList.toggle('warning', kind === 'warning');
  ui.alert.hidden = false;
}

function hideAlert() {
  ui.alert.hidden = true;
  ui.alert.textContent = '';
}

function setLoading(loading) {
  ui.submit.classList.toggle('loading', loading);
  ui.submit.setAttribute('aria-busy', String(loading));
  ui.submit.disabled = loading || cooldownTimer !== null;
}

function showToast(message) {
  ui.toast.textContent = message;
  ui.toast.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { ui.toast.hidden = true; }, 1800);
}

// ---------------------------------------------------------------------------------------------
// Clipboard
// ---------------------------------------------------------------------------------------------

async function copyToClipboard(text, button) {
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
    button.textContent = 'Copied';
    button.classList.add('copied');
    setTimeout(() => resetCopyButton(button), 1500);
    showToast('Copied to clipboard');
  } else {
    showToast('Copy failed. Select the link and press Ctrl+C.');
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

function resetCopyButton(button) {
  button.textContent = 'Copy';
  button.classList.remove('copied');
}

// ---------------------------------------------------------------------------------------------
// Recent links (localStorage)
// ---------------------------------------------------------------------------------------------

function loadRecent() {
  try {
    const parsed = JSON.parse(localStorage.getItem(RECENT_KEY) ?? '[]');
    return Array.isArray(parsed) ? parsed.filter(isValidEntry) : [];
  } catch {
    return []; // storage disabled or corrupted
  }
}

function saveRecent(entries) {
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify(entries));
  } catch {
    // storage unavailable (e.g. private browsing); recent links just won't persist
  }
}

function addRecent(link) {
  const entry = {
    shortCode: link.shortCode,
    shortUrl: link.shortUrl,
    longUrl: link.longUrl,
    redirectStatus: link.redirectStatus,
    expiresAt: link.expiresAt,
    createdAt: link.createdAt,
  };
  const others = loadRecent().filter((existing) => existing.shortCode !== entry.shortCode);
  saveRecent([entry, ...others].slice(0, MAX_RECENT));
  renderRecent();
}

function isValidEntry(entry) {
  return entry !== null && typeof entry === 'object'
    && typeof entry.shortCode === 'string'
    && typeof entry.shortUrl === 'string'
    && typeof entry.longUrl === 'string';
}

// ---------------------------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------------------------

function el(tag, properties) {
  return Object.assign(document.createElement(tag), properties);
}

/** Only ever link to http(s) URLs. */
function safeHref(url) {
  try {
    const parsed = new URL(url, location.href);
    return parsed.protocol === 'http:' || parsed.protocol === 'https:' ? parsed.href : '#';
  } catch {
    return '#';
  }
}

function displayUrl(url) {
  return String(url).replace(/^https?:\/\//, '');
}

function capitalize(text) {
  return text.charAt(0).toUpperCase() + text.slice(1);
}

/** "longUrl must start with ..." -> "The URL must start with ..." */
function humanize(detail) {
  return detail
    .replace(/^longUrl\b/, 'The URL')
    .replace(/^customAlias\b/, 'The alias')
    .replace(/^expiresAt\b/, 'The expiry time');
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

function relativeTime(iso) {
  const seconds = Math.round((new Date(iso).getTime() - Date.now()) / 1000);
  for (const [unit, size] of RELATIVE_UNITS) {
    if (Math.abs(seconds) >= size) return relativeFormat.format(Math.round(seconds / size), unit);
  }
  return relativeFormat.format(seconds, 'second');
}

function formatDate(iso) {
  return new Date(iso).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
}

function toLocalInputValue(date) {
  const pad = (n) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
    + `T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

init();
