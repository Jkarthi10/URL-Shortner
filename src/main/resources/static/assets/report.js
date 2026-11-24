// Public "Report a link" form. Prefills ?link= so error pages and other sites can link straight here.

import { $, api, renderNav, NetworkError, problemMessage } from './common.js';

const ui = {
  form: $('#report-form'),
  link: $('#link'),
  linkError: $('#link-error'),
  reason: $('#reason'),
  details: $('#details'),
  alert: $('#report-alert'),
  submit: $('#report-submit'),
  done: $('#report-done'),
  another: $('#report-another'),
};

function init() {
  renderNav();
  const prefill = new URLSearchParams(location.search).get('link');
  if (prefill) ui.link.value = prefill.slice(0, 300);

  ui.form.addEventListener('submit', onSubmit);
  ui.link.addEventListener('input', () => {
    ui.linkError.hidden = true;
    ui.link.removeAttribute('aria-invalid');
  });
  ui.another.addEventListener('click', () => {
    ui.form.reset();
    ui.done.hidden = true;
    ui.form.hidden = false;
    ui.link.focus();
  });
}

async function onSubmit(event) {
  event.preventDefault();
  ui.alert.hidden = true;
  const link = ui.link.value.trim();
  if (!link) {
    showLinkError('Paste the short link you want to report.');
    return;
  }

  ui.submit.classList.add('loading');
  ui.submit.disabled = true;
  let result;
  try {
    result = await api('POST', '/api/v1/reports', {
      link,
      reason: ui.reason.value,
      details: ui.details.value.trim() || undefined,
    });
  } catch (error) {
    result = { ok: false, status: 0, data: { detail: error instanceof NetworkError ? error.message : 'Something went wrong.' }, headers: new Headers() };
  } finally {
    ui.submit.classList.remove('loading');
    ui.submit.disabled = false;
  }

  if (result.ok) {
    ui.form.hidden = true;
    ui.done.hidden = false;
    return;
  }
  if (result.status === 404 || result.status === 400) {
    showLinkError(problemMessage(result));
    return;
  }
  ui.alert.textContent = problemMessage(result);
  ui.alert.hidden = false;
}

function showLinkError(message) {
  ui.linkError.textContent = message;
  ui.linkError.hidden = false;
  ui.link.setAttribute('aria-invalid', 'true');
  ui.link.focus();
}

init();
