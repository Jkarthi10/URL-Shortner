// "My links", API keys, and (for admins) moderation. All server data is rendered with textContent.

import {
  $, el, api, getSession, renderNav, NetworkError, problemMessage, copyToClipboard, toast, safeHref, displayUrl,
  relativeTime, formatDate, confirmClick,
} from './common.js';

const PAGE_SIZE = 20;
const EXPIRY_CHOICES = [
  ['keep', 'Keep current expiry'],
  ['never', 'Never expires'],
  ['3600', 'Expires in 1 hour'],
  ['86400', 'Expires in 24 hours'],
  ['604800', 'Expires in 7 days'],
  ['2592000', 'Expires in 30 days'],
];

const ui = {
  account: $('#account'),
  linkCount: $('#link-count'),
  links: $('#links'),
  linksEmpty: $('#links-empty'),
  linksAlert: $('#links-alert'),
  loadMore: $('#load-more'),
  keyForm: $('#key-form'),
  keyName: $('#key-name'),
  keyError: $('#key-error'),
  keys: $('#keys'),
  keysEmpty: $('#keys-empty'),
  newKey: $('#new-key'),
  newKeyValue: $('#new-key-value'),
  newKeyCopy: $('#new-key-copy'),
  usage: $('#usage-example'),
  admin: $('#admin'),
  reports: $('#reports'),
  reportsEmpty: $('#reports-empty'),
  moderateForm: $('#moderate-form'),
  moderateLink: $('#moderate-link'),
  moderateReason: $('#moderate-reason'),
  enableButton: $('#enable-btn'),
  moderateResult: $('#moderate-result'),
};

let nextPage = 0;
let totalLinks = 0;

async function init() {
  const session = await getSession();
  if (!session.authenticated) {
    location.replace('/login.html?next=/account.html');
    return;
  }
  ui.account.hidden = false;
  renderNav();

  ui.loadMore.addEventListener('click', () => loadLinks());
  ui.keyForm.addEventListener('submit', createKey);
  ui.newKeyCopy.addEventListener('click', () => copyToClipboard(ui.newKeyValue.textContent, ui.newKeyCopy));
  ui.usage.textContent = [
    `curl -X POST ${location.origin}/api/v1/urls \\`,
    '  -H "Authorization: Bearer usk_YOUR_KEY" \\',
    '  -H "Content-Type: application/json" \\',
    '  -d \'{"longUrl": "https://example.com/some/long/page"}\'',
  ].join('\n');

  loadLinks();
  loadKeys();
  if (session.user.role === 'ADMIN') {
    ui.admin.hidden = false;
    ui.moderateForm.addEventListener('submit', (event) => {
      event.preventDefault();
      moderate('disable');
    });
    ui.enableButton.addEventListener('click', () => moderate('enable'));
    loadReports();
  }
}

/** Calls the API; on an expired session, sends the user back to log in. */
async function call(method, path, body) {
  try {
    const result = await api(method, path, body);
    if (result.status === 401) {
      location.replace('/login.html?next=/account.html');
    }
    return result;
  } catch (error) {
    return { ok: false, status: 0, data: { detail: error instanceof NetworkError ? error.message : 'Something went wrong.' }, headers: new Headers() };
  }
}

// ---------------------------------------------------------------------------------------------
// My links
// ---------------------------------------------------------------------------------------------

async function loadLinks() {
  ui.loadMore.disabled = true;
  const result = await call('GET', `/api/v1/me/urls?page=${nextPage}&size=${PAGE_SIZE}`);
  ui.loadMore.disabled = false;
  if (!result.ok) {
    showLinksAlert(problemMessage(result));
    return;
  }
  const { items, hasNext, totalItems } = result.data;
  totalLinks = totalItems;
  items.forEach((link) => ui.links.append(renderLink(link)));
  ui.loadMore.hidden = !hasNext;
  nextPage += 1;
  updateLinkCount();
}

function updateLinkCount() {
  ui.linkCount.textContent = `${totalLinks} link${totalLinks === 1 ? '' : 's'}`;
  ui.linksEmpty.hidden = totalLinks > 0;
}

function renderLink(link) {
  const item = el('li', { className: `item${link.status === 'ACTIVE' ? '' : ' is-inactive'}` });
  item.dataset.code = link.shortCode;

  const statusBadge = {
    ACTIVE: el('span', { className: 'badge badge-success', textContent: 'Active' }),
    EXPIRED: el('span', { className: 'badge', textContent: 'Expired' }),
    DISABLED: el('span', { className: 'badge badge-danger', textContent: 'Disabled', title: 'Disabled by moderation' }),
  }[link.status];

  const clicks = Number(link.clicks ?? 0);
  const meta = el('div', { className: 'item-meta' }, statusBadge,
    el('span', { className: 'badge badge-clicks', textContent: `${clicks.toLocaleString()} click${clicks === 1 ? '' : 's'}` }),
    el('span', { className: 'badge', textContent: String(link.redirectStatus) }));
  if (link.expiresAt && link.status !== 'DISABLED') {
    const past = new Date(link.expiresAt) <= new Date();
    meta.append(el('span', {
      className: past ? 'badge' : 'badge badge-warn',
      textContent: past ? `Expired ${relativeTime(link.expiresAt)}` : `Expires ${relativeTime(link.expiresAt)}`,
      title: formatDate(link.expiresAt),
    }));
  }
  meta.append(el('span', { className: 'muted small', textContent: `Created ${relativeTime(link.createdAt)}`, title: formatDate(link.createdAt) }));

  const main = el('div', { className: 'item-main' },
    el('a', { className: 'item-title', href: safeHref(link.shortUrl), target: '_blank', rel: 'noopener noreferrer', textContent: displayUrl(link.shortUrl) }),
    el('span', { className: 'item-sub truncate', textContent: link.longUrl, title: link.longUrl }),
    meta,
  );

  const copy = el('button', { type: 'button', className: 'btn btn-secondary btn-sm', textContent: 'Copy' });
  copy.setAttribute('aria-label', `Copy ${displayUrl(link.shortUrl)}`);
  copy.addEventListener('click', () => copyToClipboard(link.shortUrl, copy));

  const statsPanel = el('div', { className: 'stats-panel', hidden: true });
  const stats = el('button', { type: 'button', className: 'btn btn-secondary btn-sm', textContent: 'Stats' });
  stats.setAttribute('aria-expanded', 'false');
  stats.addEventListener('click', () => {
    statsPanel.hidden = !statsPanel.hidden;
    stats.setAttribute('aria-expanded', String(!statsPanel.hidden));
    if (!statsPanel.hidden) loadStats(link, statsPanel);
  });

  const actions = el('div', { className: 'item-actions' }, copy, stats);
  const editForm = link.status === 'DISABLED' ? null : renderEditForm(link, item);
  if (editForm) {
    const edit = el('button', { type: 'button', className: 'btn btn-secondary btn-sm', textContent: 'Edit' });
    edit.setAttribute('aria-expanded', 'false');
    edit.addEventListener('click', () => {
      editForm.hidden = !editForm.hidden;
      edit.setAttribute('aria-expanded', String(!editForm.hidden));
      if (!editForm.hidden) editForm.querySelector('input, select').focus();
    });
    actions.append(edit);
  }
  const remove = el('button', { type: 'button', className: 'btn btn-danger-outline btn-sm', textContent: 'Delete' });
  confirmClick(remove, 'Confirm delete', () => deleteLink(link, item));
  actions.append(remove);

  item.append(el('div', { className: 'item-row' }, main, actions), statsPanel);
  if (editForm) item.append(editForm);
  return item;
}

/** Last 30 days of clicks as a bar chart. Counts arrive through Kafka, usually within a second or two. */
async function loadStats(link, panel) {
  panel.replaceChildren(el('p', { className: 'hint', textContent: 'Loading…' }));
  const result = await call('GET', `/api/v1/me/urls/${encodeURIComponent(link.shortCode)}/stats?days=30`);
  if (!result.ok) {
    panel.replaceChildren(el('p', { className: 'field-error', textContent: problemMessage(result) }));
    return;
  }
  const { totalClicks, days } = result.data;
  const recent = days.reduce((sum, d) => sum + d.clicks, 0);
  const peak = Math.max(1, ...days.map((d) => d.clicks));
  const label = (iso) => new Date(`${iso}T00:00:00Z`).toLocaleDateString(undefined, { day: 'numeric', month: 'short', timeZone: 'UTC' });

  const bars = el('div', { className: 'spark', role: 'img' });
  bars.setAttribute('aria-label', `${recent} clicks in the last 30 days`);
  days.forEach((d) => {
    const bar = el('div', { className: d.clicks ? 'bar' : 'bar is-zero', title: `${label(d.day)}: ${d.clicks} click${d.clicks === 1 ? '' : 's'}` });
    bar.style.height = `${Math.max(3, Math.round((d.clicks / peak) * 100))}%`;
    bars.append(bar);
  });

  panel.replaceChildren(
    el('div', { className: 'stats-head' },
      el('span', {}, el('b', { textContent: recent.toLocaleString() }), ' clicks in the last 30 days'),
      el('span', { className: 'muted small', textContent: `${totalClicks.toLocaleString()} all time · busiest day ${peak === 1 && recent === 0 ? 0 : peak}` })),
    bars,
    el('div', { className: 'spark-axis muted small' },
      el('span', { textContent: label(days[0].day) }),
      el('span', { textContent: `${label(days[days.length - 1].day)} (UTC)` })),
  );
}

function renderEditForm(link, item) {
  const permanent = link.redirectStatus === 301;
  const destination = el('input', { type: 'url', value: link.longUrl, maxLength: 2048, disabled: permanent });
  destination.setAttribute('aria-label', 'Destination URL');
  const expiry = el('select', { disabled: permanent });
  expiry.setAttribute('aria-label', 'Expiry');
  EXPIRY_CHOICES.forEach(([value, label]) => expiry.append(el('option', { value, textContent: label })));
  const error = el('p', { className: 'field-error', hidden: true });
  const save = el('button', { type: 'submit', className: 'btn btn-primary btn-sm', textContent: 'Save' });
  const cancel = el('button', { type: 'button', className: 'btn-text', textContent: 'Cancel' });

  const form = el('form', { className: 'edit-form', hidden: true, noValidate: true },
    el('div', { className: 'edit-grid' }, destination, expiry),
    permanent ? el('p', { className: 'hint', textContent: "301 links can't be edited: browsers have already cached them." }) : '',
    error,
    el('div', { className: 'edit-actions' }, save, cancel),
  );
  cancel.addEventListener('click', () => { form.hidden = true; });

  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    error.hidden = true;
    const body = {};
    const newUrl = destination.value.trim();
    if (newUrl && newUrl !== link.longUrl) body.longUrl = newUrl;
    if (expiry.value === 'never') {
      if (link.expiresAt) body.removeExpiry = true;
    } else if (expiry.value !== 'keep') {
      body.expiresAt = new Date(Date.now() + Number(expiry.value) * 1000).toISOString();
    }
    if (Object.keys(body).length === 0) {
      form.hidden = true;
      return;
    }
    save.disabled = true;
    const result = await call('PATCH', `/api/v1/urls/${encodeURIComponent(link.shortCode)}`, body);
    save.disabled = false;
    if (result.ok) {
      item.replaceWith(renderLink(result.data));
      toast('Link updated');
    } else {
      error.textContent = problemMessage(result);
      error.hidden = false;
    }
  });
  return form;
}

async function deleteLink(link, item) {
  const result = await call('DELETE', `/api/v1/urls/${encodeURIComponent(link.shortCode)}`);
  if (result.ok) {
    item.remove();
    totalLinks -= 1;
    updateLinkCount();
    toast('Link deleted');
  } else {
    toast(problemMessage(result));
  }
}

function showLinksAlert(message) {
  ui.linksAlert.textContent = message;
  ui.linksAlert.hidden = false;
}

// ---------------------------------------------------------------------------------------------
// API keys
// ---------------------------------------------------------------------------------------------

async function loadKeys() {
  const result = await call('GET', '/api/v1/me/api-keys');
  if (!result.ok) return;
  ui.keys.replaceChildren(...result.data.map(renderKey));
  ui.keysEmpty.hidden = result.data.length > 0;
}

function renderKey(key) {
  const item = el('li', { className: 'item' });
  const main = el('div', { className: 'item-main' },
    el('span', { className: 'item-title', textContent: key.name }),
    el('code', { className: 'item-sub', textContent: `${key.prefix}…` }),
    el('div', { className: 'item-meta' },
      el('span', { className: 'muted small', textContent: `Created ${relativeTime(key.createdAt)}` }),
      el('span', { className: 'muted small', textContent: key.lastUsedAt ? `Last used ${relativeTime(key.lastUsedAt)}` : 'Never used' })),
  );
  const revoke = el('button', { type: 'button', className: 'btn btn-danger-outline btn-sm', textContent: 'Revoke' });
  revoke.setAttribute('aria-label', `Revoke key ${key.name}`);
  confirmClick(revoke, 'Confirm revoke', async () => {
    const result = await call('DELETE', `/api/v1/me/api-keys/${encodeURIComponent(key.id)}`);
    if (result.ok) {
      item.remove();
      ui.keysEmpty.hidden = ui.keys.children.length > 0;
      if (ui.newKey.dataset.keyId === key.id) ui.newKey.hidden = true; // don't keep showing a dead key
      toast('Key revoked');
    } else {
      toast(problemMessage(result));
    }
  });
  item.append(el('div', { className: 'item-row' }, main, el('div', { className: 'item-actions' }, revoke)));
  return item;
}

async function createKey(event) {
  event.preventDefault();
  ui.keyError.hidden = true;
  const name = ui.keyName.value.trim();
  if (!name) {
    ui.keyError.textContent = 'Give the key a name so you can recognise it later.';
    ui.keyError.hidden = false;
    ui.keyName.focus();
    return;
  }
  const result = await call('POST', '/api/v1/me/api-keys', { name });
  if (!result.ok) {
    ui.keyError.textContent = problemMessage(result);
    ui.keyError.hidden = false;
    return;
  }
  ui.keyName.value = '';
  ui.newKeyValue.textContent = result.data.key;
  ui.newKey.dataset.keyId = result.data.id;
  ui.newKey.hidden = false;
  ui.keys.prepend(renderKey({ ...result.data, lastUsedAt: null }));
  ui.keysEmpty.hidden = true;
  ui.newKeyCopy.focus();
}

// ---------------------------------------------------------------------------------------------
// Moderation (admins only; the server enforces this too)
// ---------------------------------------------------------------------------------------------

async function loadReports() {
  const result = await call('GET', '/api/v1/admin/reports');
  if (!result.ok) return;
  ui.reports.replaceChildren(...result.data.map(renderReport));
  ui.reportsEmpty.hidden = result.data.length > 0;
}

function renderReport(report) {
  const item = el('li', { className: 'item' });
  const link = report.link;
  const main = el('div', { className: 'item-main' },
    link
      ? el('a', { className: 'item-title', href: safeHref(link.shortUrl), target: '_blank', rel: 'noopener noreferrer', textContent: displayUrl(link.shortUrl) })
      : el('span', { className: 'item-title', textContent: `${report.shortCode} (deleted)` }),
    el('span', { className: 'item-sub truncate', textContent: link ? `→ ${link.longUrl}` : 'The link no longer exists.', title: link?.longUrl ?? '' }),
    el('div', { className: 'item-meta' },
      el('span', { className: 'badge badge-danger', textContent: report.reason.toLowerCase() }),
      link && link.status !== 'ACTIVE' ? el('span', { className: 'badge', textContent: link.status.toLowerCase() }) : '',
      el('span', { className: 'muted small', textContent: `Reported ${relativeTime(report.createdAt)}` })),
  );
  if (report.details) {
    main.append(el('p', { className: 'report-details', textContent: `“${report.details}”` }));
  }

  const actions = el('div', { className: 'item-actions' });
  if (link && link.status !== 'DISABLED') {
    const disable = el('button', { type: 'button', className: 'btn btn-danger btn-sm', textContent: 'Disable link' });
    confirmClick(disable, 'Confirm disable', async () => {
      const result = await call('POST', `/api/v1/admin/urls/${encodeURIComponent(report.shortCode)}/disable`,
        { reason: `Reported as ${report.reason.toLowerCase()}` });
      if (result.ok) {
        toast('Link disabled');
        loadReports(); // its reports were closed automatically
      } else {
        toast(problemMessage(result));
      }
    });
    actions.append(disable);
  }
  const dismiss = el('button', { type: 'button', className: 'btn btn-secondary btn-sm', textContent: 'Dismiss' });
  dismiss.addEventListener('click', async () => {
    const result = await call('POST', `/api/v1/admin/reports/${encodeURIComponent(report.id)}/dismiss`);
    if (result.ok) {
      item.remove();
      ui.reportsEmpty.hidden = ui.reports.children.length > 0;
      toast('Report dismissed');
    } else {
      toast(problemMessage(result));
    }
  });
  actions.append(dismiss);

  item.append(el('div', { className: 'item-row' }, main, actions));
  return item;
}

async function moderate(action) {
  const code = extractCode(ui.moderateLink.value);
  if (!code) {
    ui.moderateResult.textContent = 'Enter a short link or code.';
    return;
  }
  const body = action === 'disable' ? { reason: ui.moderateReason.value.trim() || undefined } : undefined;
  const result = await call('POST', `/api/v1/admin/urls/${encodeURIComponent(code)}/${action}`, body);
  ui.moderateResult.textContent = result.ok
    ? `${displayUrl(result.data.shortUrl)} is now ${result.data.status.toLowerCase()}.`
    : problemMessage(result);
  if (result.ok) loadReports();
}

function extractCode(value) {
  const trimmed = value.trim().replace(/[?#].*$/, '').replace(/\/+$/, '');
  const code = trimmed.slice(trimmed.lastIndexOf('/') + 1);
  return /^[A-Za-z0-9_-]{1,32}$/.test(code) ? code : null;
}

init();
