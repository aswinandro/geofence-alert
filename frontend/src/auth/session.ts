import { api } from '../api/client';
import type { LoginResponse, User } from '../api/types';

export interface Session {
  token: string;
  user: User;
  expiresAt: number;
}

const KEY = 'geofence-alert.session';

/**
 * The signed-in user. Kept in sessionStorage so a page reload does not sign the operator out,
 * while closing the tab does. The token is never logged or put in a URL.
 */
class SessionStore {
  private current: Session | null = this.load();
  private readonly listeners = new Set<() => void>();
  private signOutReason: string | null = null;

  /** The session if it has not expired. No side effects: expiry is acted on by the App's timer. */
  get session(): Session | null {
    return this.current && this.current.expiresAt > Date.now() ? this.current : null;
  }

  /** Why the last session ended, if it was not the user's choice. */
  get reason(): string | null {
    return this.signOutReason;
  }

  token = (): string | null => this.session?.token ?? null;

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };

  snapshot = (): Session | null => this.current;

  async signIn(username: string, password: string): Promise<User> {
    const response = await api<LoginResponse>('/api/v1/auth/login', {
      method: 'POST',
      body: { username, password },
      skipAuth: true,
    });
    const session: Session = {
      token: response.accessToken,
      user: response.user,
      expiresAt: Date.now() + response.expiresInSec * 1000,
    };
    if (session.user.role === 'INGEST') {
      // The feed account may not read alerts; do not keep its token.
      throw new Error('This account is for the position feed. Sign in with an operator or supervisor account.');
    }
    this.signOutReason = null;
    this.set(session);
    return session.user;
  }

  signOut(): void {
    this.signOutReason = null;
    this.set(null);
  }

  /** Ends the session for a reason the user should see on the sign-in page. */
  end(reason: string): void {
    if (this.current !== null) {
      this.signOutReason = reason;
      this.set(null);
    }
  }

  private set(session: Session | null): void {
    this.current = session;
    try {
      if (session) {
        sessionStorage.setItem(KEY, JSON.stringify(session));
      } else {
        sessionStorage.removeItem(KEY);
      }
    } catch {
      // storage unavailable (private mode): the session lives in memory only
    }
    for (const listener of this.listeners) {
      listener();
    }
  }

  private load(): Session | null {
    try {
      const raw = sessionStorage.getItem(KEY);
      if (!raw) {
        return null;
      }
      const session = JSON.parse(raw) as Session;
      return session.expiresAt > Date.now() ? session : null;
    } catch {
      return null;
    }
  }
}

export const sessionStore = new SessionStore();
