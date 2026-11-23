# Zone Watch — Operator Console

This is the **frontend** (the operator console) for the Zone Watch geofence
system. It is a single-page app built with **Vite + React 18 + TypeScript**.

It talks to the backend on the **same origin** (`/api`). It never requests
anything from another host — no CDN, no web fonts, no public map tiles, no
telemetry. This makes it safe to run on an air-gapped network.

> **New to this codebase?** Start with `src/main.tsx` (the entry point), then
> `src/App.tsx` (the root component). After that, read the "Project layout"
> section below to see where each piece lives. Each file has comments at the
> top explaining what it does and why.

## Prerequisites

- Node.js 20.x
- The backend running on `http://localhost:8081` (the dev server proxies
  `/api` and `/health` to it).

## Scripts

| Script | What it does |
|--------|--------------|
| `npm run dev` | Start the Vite dev server (proxies `/api` and `/health` to `http://localhost:8081`). |
| `npm run build` | Type-check (`tsc --noEmit`) then build the production bundle with Vite. |
| `npm run typecheck` | Strict type-check only (no build). |
| `npm run lint` | Run ESLint with `@typescript-eslint` (forbids `any`). |
| `npm run preview` | Serve the production build locally on port 8080. |
| `npm test` | Run the Vitest unit tests (geometry, backoff). |
| `npm run test:watch` | Run the unit tests in watch mode while you code. |

## Project layout

```
src/
├── main.tsx        # Entry point: renders the app, wires the API client + token.
├── App.tsx         # Root component: login screen OR the operator console.
├── styles.css      # All styling (plain CSS, no framework).
├── api/            # How the app talks to the backend.
│   ├── client.ts   #   fetch wrapper (auth header, error handling).
│   ├── types.ts    #   TypeScript types mirroring the backend contract.
│   └── *.ts        #   One file per resource (alerts, assets, auth, zones, stats).
├── state/          # Redux Toolkit store + "slices" (one slice per concern).
│   ├── store.ts    #   The single Redux store + typed hooks.
│   ├── authSlice   #   Sign-in token (kept in memory only, never saved).
│   ├── alertsSlice #   Active alerts (the single source of truth).
│   ├── connectionSlice # live / reconnecting / offline status.
│   └── uiSlice     #   UI selections, zones, dialog state.
├── live/           # Real-time data that lives OUTSIDE React (for performance).
│   ├── positionStore.ts  # A Map of current asset positions.
│   ├── viewportPoller.ts # Polls the backend for positions in view.
│   ├── alertFeed.ts      # Reads the live alert stream (SSE via fetch).
│   └── backoff.ts        # Exponential backoff for reconnects.
├── map/            # The map (Leaflet). Empty style, no external tiles.
│   ├── MapView.tsx #   The map React component.
│   └── *.ts        #   Layers, geometry, heading icon, graticule.
├── components/     # Reusable UI widgets (panels, dialogs, tables, forms).
├── a11y/           # Accessibility helpers (screen-reader announcer, focus trap).
└── test/           # Vitest setup only.
```

## State design (the two data planes)

There are two data planes by design. Understanding this split is the key to
understanding the app:

1. **Live positions live outside React/Redux.** A plain mutable `Map` keyed by
   `assetId` (`src/live/positionStore.ts`) holds current positions. The viewport
   poller writes into it; `MapView` reads from it on a `requestAnimationFrame`
   loop and pushes the data straight into the map. Thousands of updates per
   second never touch React, so the rest of the UI never re-renders on each fix.

2. **Everything else is one small Redux store** (`src/state/`): `authSlice`
   (token in **memory only**, never `localStorage`), `alertsSlice` (single
   source of truth for active alerts), `connectionSlice`
   (live/reconnecting/offline), `uiSlice` (selections, zones, dialog state).

### Session
The bearer token is held in the `authSlice` and read by the API client through a
provider — it is never persisted. `expiresInSec` is watched and any 401 returns
the operator to sign-in.

### Alerts
Open + claimed alerts are loaded by paging `nextCursor` until null. The alert
feed (`src/live/alertFeed.ts`) reads the SSE stream with `fetch` + a stream
reader (native `EventSource` cannot send the `Authorization` header), remembers
the last event id (`Last-Event-ID` on reconnect), and **always reconciles with a
fresh list after a reconnect**. Commands (claim/release/resolve) wait for the
server answer — **no optimistic updates** — and map every problem code to a
specific message (never a generic "something went wrong").

### Connection resilience
A connection badge shows live/reconnecting/offline. After a 30 s network loss the
console becomes correct again **without a page reload** (reload alerts, resume
the stream, refetch the viewport) using exponential backoff with full jitter
capped at 10 s (`src/live/backoff.ts`).

### Map
Leaflet with an **empty style** (a single background layer, no tiles). The
heading icon is drawn on a canvas and registered with `map.addImage`; the symbol
layer rotates it by `headingDeg`. RESTRICTED and ADVISORY zones are visually
distinct by **outline pattern** (thick solid vs dashed), not by colour alone.

### Accessibility (WCAG 2.1 AA)
Full keyboard operation, visible focus, logical tab order, a **focus-trapped**
Resolve dialog (Escape closes, focus restored), colour never used alone, ≥4.5:1
text contrast, and a single polite `aria-live` region that **groups** new-alert
announcements ("3 new alerts") at most every 5 s (`src/a11y/announcer.ts`).

## Version

`1.1.0` — adds `sourceType` display in asset detail and track (SATELLITE / GROUND
/ MOBILE / UNKNOWN) when the backend provides it.
