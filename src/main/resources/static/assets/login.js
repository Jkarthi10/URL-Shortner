// Log in / sign up. On success the server starts a session (cookie) and returns a CSRF token.

import { $, api, getSession, setSession, NetworkError, problemMessage } from './common.js';

const ui = {
  tabLogin: $('#tab-login'),
  tabSignup: $('#tab-signup'),
  title: $('#auth-title'),
  sub: $('#auth-sub'),
  form: $('#auth-form'),
  email: $('#email'),
  password: $('#password'),
  passwordHint: $('#password-hint'),
  togglePassword: $('#toggle-password'),
  alert: $('#auth-alert'),
  submit: $('#auth-submit'),
};

const MODES = {
  login: {
    title: 'Welcome back',
    sub: 'Log in to see and manage your links.',
    button: 'Log in',
    autocomplete: 'current-password',
  },
  signup: {
    title: 'Create your account',
    sub: 'Keep track of your links, edit or delete them, and get API keys.',
    button: 'Sign up',
    autocomplete: 'new-password',
  },
};

let mode = 'login';

async function init() {
  // Already signed in? Go straight to the account page.
  const session = await getSession();
  if (session.authenticated) {
    location.replace(nextUrl());
    return;
  }

  setMode(location.hash === '#signup' ? 'signup' : 'login');
  ui.tabLogin.addEventListener('click', () => setMode('login'));
  ui.tabSignup.addEventListener('click', () => setMode('signup'));
  window.addEventListener('hashchange', () => setMode(location.hash === '#signup' ? 'signup' : 'login'));
  ui.togglePassword.addEventListener('click', () => {
    const show = ui.password.type === 'password';
    ui.password.type = show ? 'text' : 'password';
    ui.togglePassword.textContent = show ? 'Hide' : 'Show';
  });
  ui.form.addEventListener('input', (event) => clearError(event.target.name));
  ui.form.addEventListener('submit', onSubmit);
  ui.email.focus();
}

function setMode(next) {
  mode = next;
  const config = MODES[mode];
  ui.tabLogin.setAttribute('aria-selected', String(mode === 'login'));
  ui.tabSignup.setAttribute('aria-selected', String(mode === 'signup'));
  ui.title.textContent = config.title;
  ui.sub.textContent = config.sub;
  ui.submit.querySelector('.btn-label').textContent = config.button;
  ui.password.autocomplete = config.autocomplete;
  ui.passwordHint.hidden = mode !== 'signup';
  document.title = `${config.button} · URL Shortener`;
  hideAlert();
  history.replaceState(null, '', mode === 'signup' ? '#signup' : location.pathname + location.search);
}

async function onSubmit(event) {
  event.preventDefault();
  hideAlert();
  const email = ui.email.value.trim();
  const password = ui.password.value;

  if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email)) {
    showError('email', 'Enter a valid email address.');
    return;
  }
  if (!password) {
    showError('password', 'Enter your password.');
    return;
  }
  if (mode === 'signup' && password.length < 10) {
    showError('password', 'Use at least 10 characters.');
    return;
  }

  setLoading(true);
  let result;
  try {
    result = await api('POST', `/api/v1/auth/${mode}`, { email, password });
  } catch (error) {
    showAlert(error instanceof NetworkError ? error.message : 'Something went wrong. Try again.');
    setLoading(false);
    return;
  }

  if (result.ok) {
    setSession(result.data);
    location.assign(nextUrl());
    return;
  }
  setLoading(false);
  if (result.status === 409) {
    showAlert(result.data?.detail ?? 'That email is already registered.');
    setMode('login');
    return;
  }
  if (result.data?.errors?.email) {
    showError('email', 'Enter a valid email address.');
    return;
  }
  showAlert(problemMessage(result));
}

/** Where to go after signing in. Only same-site paths, so ?next= can't be used for an open redirect. */
function nextUrl() {
  const next = new URLSearchParams(location.search).get('next');
  return next && next.startsWith('/') && !next.startsWith('//') ? next : '/account.html';
}

function showError(field, message) {
  const element = document.getElementById(`${field}-error`);
  element.textContent = message;
  element.hidden = false;
  const input = ui[field];
  input.setAttribute('aria-invalid', 'true');
  input.focus();
}

function clearError(field) {
  const element = document.getElementById(`${field}-error`);
  if (!element) return;
  element.hidden = true;
  ui[field]?.removeAttribute('aria-invalid');
}

function showAlert(message) {
  ui.alert.textContent = message;
  ui.alert.hidden = false;
}

function hideAlert() {
  ui.alert.hidden = true;
  ui.alert.textContent = '';
}

function setLoading(loading) {
  ui.submit.classList.toggle('loading', loading);
  ui.submit.disabled = loading;
}

init();
