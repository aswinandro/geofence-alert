import type { Problem } from './types';

/** A failed API call, carrying the server's problem (or a synthesised one for network failures). */
export class ApiError extends Error {
  readonly status: number;
  readonly problem: Problem;

  constructor(problem: Problem) {
    super(problem.detail ?? problem.title);
    this.name = 'ApiError';
    this.status = problem.status;
    this.problem = problem;
  }

  get code(): string {
    return this.problem.code;
  }
}

export const NETWORK_ERROR = 'NETWORK_ERROR';

interface ApiConfig {
  token: () => string | null;
  onUnauthorized: () => void;
}

let config: ApiConfig = { token: () => null, onUnauthorized: () => undefined };

/** Wires the client to the session: where the token comes from and what a 401 does. */
export function configureApi(next: ApiConfig): void {
  config = next;
}

export function currentToken(): string | null {
  return config.token();
}

export function reportUnauthorized(): void {
  config.onUnauthorized();
}

/**
 * A request id for X-Request-Id, so a console action can be found in the backend logs.
 * crypto.randomUUID exists only in secure contexts (https or localhost); the console is usually
 * opened over plain http on a site network, so this uses getRandomValues, which is always there.
 */
export function newRequestId(): string {
  const bytes = new Uint8Array(12);
  crypto.getRandomValues(bytes);
  return 'ui-' + Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

export function authHeaders(): Record<string, string> {
  const token = config.token();
  return token ? { Authorization: `Bearer ${token}` } : {};
}

function isProblem(value: unknown): value is Problem {
  return typeof value === 'object' && value !== null && 'code' in value && 'status' in value;
}

async function readProblem(response: Response): Promise<Problem> {
  try {
    const body: unknown = await response.json();
    if (isProblem(body)) {
      return body;
    }
  } catch {
    // not JSON: fall through to a generic problem
  }
  return { title: response.statusText || 'Request failed', status: response.status, code: 'INTERNAL_ERROR' };
}

export interface RequestOptions {
  method?: 'GET' | 'POST';
  body?: unknown;
  signal?: AbortSignal;
  /** The login call must not sign the user out on 401. */
  skipAuth?: boolean;
}

/** Calls the API on the same origin and returns the parsed JSON body, or throws ApiError. */
export async function api<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const headers: Record<string, string> = {
    Accept: 'application/json',
    'X-Request-Id': newRequestId(),
    ...(options.skipAuth ? {} : authHeaders()),
  };
  const init: RequestInit = { method: options.method ?? 'GET', headers, cache: 'no-store' };
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json';
    init.body = JSON.stringify(options.body);
  }
  if (options.signal) {
    init.signal = options.signal;
  }
  let response: Response;
  try {
    response = await fetch(path, init);
  } catch (e) {
    if (e instanceof DOMException && e.name === 'AbortError') {
      throw e;
    }
    throw new ApiError({ title: 'Server not reachable', status: 0, code: NETWORK_ERROR });
  }
  if (!response.ok) {
    const problem = await readProblem(response);
    if (response.status === 401 && !options.skipAuth) {
      config.onUnauthorized();
    }
    throw new ApiError(problem);
  }
  return (await response.json()) as T;
}

/** Reads every page of a cursor-paged endpoint (bounded by the server's page size). */
export async function allPages<T>(path: string, signal?: AbortSignal): Promise<T[]> {
  const items: T[] = [];
  let cursor: string | null = null;
  do {
    const separator = path.includes('?') ? '&' : '?';
    const url: string = cursor === null ? path : `${path}${separator}cursor=${encodeURIComponent(cursor)}`;
    const page: { items: T[]; nextCursor: string | null } = await api(url, signal ? { signal } : {});
    items.push(...page.items);
    cursor = page.nextCursor;
  } while (cursor !== null);
  return items;
}
