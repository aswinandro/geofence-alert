import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { configureApi } from '../api/client';
import type { LiveAlert, User } from '../api/types';
import { VersionedStore } from '../live/versionedStore';
import { AlertPanel } from './AlertPanel';

const op1: User = { username: 'op01', role: 'OPERATOR' };

function alert(n: number): LiveAlert {
  return {
    alertId: String(n),
    assetId: `AST-${String(n).padStart(5, '0')}`,
    zoneId: 'Z-01',
    status: 'OPEN',
    openedAt: new Date(Date.UTC(2026, 10, 2, 6, 0, n)).toISOString(),
    triggerReportId: `r${n}`,
    version: n,
  };
}

describe('AlertPanel', () => {
  beforeEach(() => {
    configureApi({ token: () => 't', onUnauthorized: () => undefined });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  // Found by the browser check: with more open alerts than one drawn page (100), claiming the
  // first one moved it behind every open alert, off the page, and focus fell back to the page.
  it('keeps a just-claimed alert in place, with focus on its Resolve button', async () => {
    const store = new VersionedStore<LiveAlert>((a) => a.alertId);
    store.upsert(Array.from({ length: 150 }, (_, i) => alert(i + 1)));
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify({ ...alert(1), status: 'CLAIMED', claimedBy: 'op01' }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        }),
      ),
    );
    const user = userEvent.setup();
    render(<AlertPanel alerts={store} user={op1} zonesById={new Map()} onShowAsset={() => undefined} />);

    const firstClaim = screen.getAllByRole('button', { name: 'Claim' })[0];
    firstClaim?.focus();
    await user.keyboard('{Enter}');

    await waitFor(() => expect(screen.getByRole('button', { name: 'Resolve…' })).toHaveFocus());
    const firstItem = screen.getAllByRole('article')[0];
    expect(firstItem).toHaveTextContent('#1');
    expect(firstItem).toHaveTextContent('Claimed by you');
  });
});
