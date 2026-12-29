'use strict';
const $ = id => document.getElementById(id);
const form = $('authForm');
const registering = form.dataset.mode === 'register';

function setError(field, text) {
  const error = $(field + 'Error');
  error.textContent = text;
  error.hidden = !text;
  $(field)?.setAttribute('aria-invalid', String(Boolean(text)));
}

$('togglePassword').addEventListener('click', event => {
  const show = $('password').type === 'password';
  $('password').type = show ? 'text' : 'password';
  event.target.textContent = show ? 'Hide' : 'Show';
  event.target.setAttribute('aria-label', show ? 'Hide password' : 'Show password');
  event.target.setAttribute('aria-pressed', String(show));
});

const post = (path, body) => fetch(path, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(body),
});

form.addEventListener('submit', async event => {
  event.preventDefault();
  const username = $('username').value.trim();
  const password = $('password').value;
  setError('username', !username ? 'Enter your username.' : registering && username.length < 3 ? 'Use at least 3 characters.' : '');
  setError('password', !password ? 'Enter your password.' : registering && password.length < 8 ? 'Use at least 8 characters.' : '');
  setError('form', '');
  const invalid = form.querySelector('[aria-invalid="true"]');
  if (invalid) return invalid.focus();

  const button = $('submit');
  const label = button.textContent;
  button.disabled = true;
  button.textContent = registering ? 'Creating account…' : 'Signing in…';
  try {
    if (registering) {
      const created = await post('/api/register', { username, password });
      if (!created.ok) return setError('form', await created.text());
    }
    const signedIn = await post('/api/login', { username, password });
    if (!signedIn.ok) return setError('form', await signedIn.text());
    location.href = '/';
  } catch {
    setError('form', 'Can’t reach the phone. Check that you’re on the same network and sharing is still on.');
  } finally {
    button.disabled = false;
    button.textContent = label;
  }
});
