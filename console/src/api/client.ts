/**
 * fetch wrapper: bearer header, application/problem+json parsing, 401 handling.
 *
 * Same origin only — every path is relative (`/api/...`); the browser must
 * never resolve a request to another host. The token is held in memory by the
 * Redux store and read through a provider configured at start-up, so this
 * module never imports Redux (no cycle, and the token never touches storage).
 */
import type { Problem, ProblemCode } from './types';

export class ApiError extends Error {
  readonly code: ProblemCode;
  readonly status: number;
  readonly detail?: string;
  readonly problem: Problem;

  constructor(problem: Problem) {
    super(problem.detail || problem.title);
    this.name = 'ApiError';
    this.problem = problem;
    this.code = problem.code;
    this.status = problem.status;
    this.detail = problem.detail;
  }
}

interface ClientConfig {
  /** Returns the in-memory bearer token, or null when unauthenticated. */
  token: () => string | null;
  /** Called on any 401 so the app can return to the sign-in screen. */
  onUnauthorized: () => void;
}

let config: ClientConfig = {
  token: () => null,
  onUnauthorized: () => {},
};

export function configureClient(cfg: ClientConfig): void {
  config = cfg;
}

const JSON_RE = /application\/json/i;

async function parseProblem(res: Response): Promise<never> {
  let problem: Problem;
  try {
    const body = (await res.json()) as Partial<Problem>;
    problem = {
      type: body.type ?? 'about:blank',
      title: body.title ?? res.statusText,
      status: body.status ?? res.status,
      code: (body.code as ProblemCode) ?? 'INTERNAL_ERROR',
      detail: body.detail,
      instance: body.instance,
    };
  } catch {
    // Non-JSON error body: synthesize a minimal problem.
    problem = {
      type: 'about:blank',
      title: res.statusText,
      status: res.status,
      code: 'INTERNAL_ERROR',
    };
  }
  throw new ApiError(problem);
}

interface RequestOptions {
  method?: 'GET' | 'POST';
  body?: unknown;
  signal?: AbortSignal;
  /** Send a JSON body instead of no body. */
  json?: boolean;
}

export async function request<T>(path: string, opts: RequestOptions = {}): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' };
  const token = config.token();
  if (token) headers.Authorization = `Bearer ${token}`;

  let body: BodyInit | undefined;
  if (opts.body !== undefined && opts.json !== false) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(opts.body);
  } else if (typeof opts.body === 'string') {
    body = opts.body;
  }

  let res: Response;
  try {
    res = await fetch(path, {
      method: opts.method ?? 'GET',
      headers,
      body,
      signal: opts.signal,
      // Same-origin credentials are irrelevant (bearer is in the header), but
      // be explicit: never send cookies to another origin.
      credentials: 'same-origin',
      mode: 'same-origin',
    });
  } catch (e) {
    if ((e as Error).name === 'AbortError') throw e;
    // Network failure (offline / DNS / CORS). Surface as a generic problem so
    // the connection layer can react; never leak the URL beyond same-origin.
    throw new ApiError({
      type: 'about:blank',
      title: 'Network error',
      status: 0,
      code: 'INTERNAL_ERROR',
      detail: 'Request failed; the backend may be unreachable.',
    });
  }

  if (res.status === 401) config.onUnauthorized();
  if (!res.ok) await parseProblem(res);

  if (res.status === 204) return undefined as T;

  const ct = res.headers.get('content-type') ?? '';
  if (JSON_RE.test(ct)) return (await res.json()) as T;
  return (await res.text()) as unknown as T;
}

export const http = {
  get<T>(path: string, signal?: AbortSignal): Promise<T> {
    return request<T>(path, { method: 'GET', signal });
  },
  post<T>(path: string, body?: unknown, opts: { json?: boolean } = {}): Promise<T> {
    return request<T>(path, { method: 'POST', body, json: opts.json ?? true });
  },
};

/**
 * The fixed contract returns pages as `{ items, nextCursor }` / `{ items }`,
 * but a real backend in progress may return a bare array. Normalize both so
 * the console works against either without changing call sites.
 */
export function asPage<T>(res: T[] | { items: T[]; nextCursor?: string | null }): {
  items: T[];
  nextCursor: string | null;
} {
  if (Array.isArray(res)) return { items: res, nextCursor: null };
  return { items: res.items ?? [], nextCursor: res.nextCursor ?? null };
}

export function asItems<T>(res: T[] | { items: T[] }): T[] {
  if (Array.isArray(res)) return res;
  return res.items ?? [];
}

/** True when an ApiError carries the given problem code. */
export function isProblemCode(err: unknown, code: ProblemCode): err is ApiError {
  return err instanceof ApiError && err.code === code;
}
