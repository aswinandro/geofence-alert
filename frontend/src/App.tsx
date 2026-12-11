import { useEffect } from 'react';

import { configureApi } from './api/client';
import { LoginPage } from './auth/LoginPage';
import { sessionStore } from './auth/session';
import { useExternal } from './live/hooks';
import { ConsoleShell } from './shell/ConsoleShell';

configureApi({
  token: sessionStore.token,
  onUnauthorized: () => sessionStore.end('Your session has ended. Please sign in again.'),
});

export function App() {
  const session = useExternal(sessionStore.subscribe, sessionStore.snapshot);

  useEffect(() => {
    document.title = session ? `Alerts — ${session.user.username}` : 'Sign in — Geofence Alert Console';
  }, [session]);

  if (!session) {
    return <LoginPage reason={sessionStore.reason} />;
  }
  // A new session gets fresh stores and a fresh connection.
  return <ConsoleShell key={session.token} user={session.user} />;
}
