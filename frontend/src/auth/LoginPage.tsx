import { useEffect, useRef, useState, type FormEvent } from 'react';

import { ApiError, NETWORK_ERROR } from '../api/client';
import { sessionStore } from './session';

export function LoginPage({ reason }: { reason: string | null }) {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const userRef = useRef<HTMLInputElement>(null);
  const errorRef = useRef<HTMLParagraphElement>(null);

  useEffect(() => {
    userRef.current?.focus();
  }, []);

  useEffect(() => {
    if (error) errorRef.current?.focus();
  }, [error]);

  async function submit(event: FormEvent): Promise<void> {
    event.preventDefault();
    if (!username || !password) {
      setError('Enter your username and password.');
      return;
    }
    setBusy(true);
    setError(null);
    try {
      await sessionStore.signIn(username, password);
    } catch (e) {
      setPassword('');
      if (e instanceof ApiError) {
        setError(
          e.status === 401
            ? 'Wrong username or password.'
            : e.code === NETWORK_ERROR
              ? 'The server cannot be reached. Check the connection and try again.'
              : `Sign-in failed (${e.code}).`,
        );
      } else {
        setError(e instanceof Error ? e.message : 'Sign-in failed.');
      }
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="login">
      <form className="login__form" onSubmit={(e) => void submit(e)} noValidate aria-labelledby="login-title">
        <h1 id="login-title">Geofence Alert Console</h1>
        {reason ? <p className="notice">{reason}</p> : null}
        <label htmlFor="username">Username</label>
        <input
          id="username"
          ref={userRef}
          autoComplete="username"
          value={username}
          onChange={(e) => setUsername(e.target.value)}
          aria-invalid={error !== null}
        />
        <label htmlFor="password">Password</label>
        <input
          id="password"
          type="password"
          autoComplete="current-password"
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          aria-invalid={error !== null}
        />
        {error ? (
          <p className="field-error" role="alert" ref={errorRef} tabIndex={-1}>
            {error}
          </p>
        ) : null}
        <button type="submit" className="button button--primary" disabled={busy}>
          {busy ? 'Signing in…' : 'Sign in'}
        </button>
      </form>
    </main>
  );
}
