import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { configureApi } from '../api/client';
import type { Alert, User } from '../api/types';
import { AlertItem } from './AlertItem';

const op1: User = { username: 'op01', role: 'OPERATOR' };

const base: Alert & { version: number } = {
  alertId: '42',
  assetId: 'AST-00417',
  zoneId: 'Z-08',
  status: 'OPEN',
  openedAt: '2026-11-02T06:00:05.120Z',
  triggerReportId: 'r1',
  version: 3,
};

function reply(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': status >= 400 ? 'application/problem+json' : 'application/json' },
  });
}

describe('AlertItem', () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
    configureApi({ token: () => 't', onUnauthorized: () => undefined });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('explains a lost claim race by name, not as a generic error, and keeps focus on the explanation', async () => {
    fetchMock.mockResolvedValue(
      reply(409, { status: 409, title: 'Conflict', code: 'ALERT_ALREADY_CLAIMED', detail: 'x', claimedBy: 'op07' }),
    );
    const done = vi.fn();
    render(<AlertItem alert={base} user={op1} zoneName="Hotel Line" onCommandDone={done} onShowAsset={() => undefined} now={Date.now()} />);

    await userEvent.click(screen.getByRole('button', { name: 'Claim' }));

    const message = await screen.findByRole('alert');
    expect(message).toHaveTextContent('op07 claimed this alert first. Nothing was changed');
    expect(message).toHaveFocus();
    expect(done).not.toHaveBeenCalled();
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/alerts/42/claim');
  });

  it('claims, then resolves with a note using only the keyboard', async () => {
    const user = userEvent.setup();
    const done = vi.fn();
    fetchMock.mockResolvedValueOnce(reply(200, { ...base, status: 'CLAIMED', claimedBy: 'op01' }));
    const { rerender } = render(
      <AlertItem alert={base} user={op1} zoneName="Hotel Line" onCommandDone={done} onShowAsset={() => undefined} now={Date.now()} />,
    );

    // Tab to Claim and press Enter.
    await user.tab(); // Show asset
    await user.tab(); // Claim
    expect(screen.getByRole('button', { name: 'Claim' })).toHaveFocus();
    await user.keyboard('{Enter}');
    await vi.waitFor(() => expect(done).toHaveBeenCalledWith('claim', expect.objectContaining({ status: 'CLAIMED' }), 3));

    // The live update arrives; focus lands on Resolve, not on the page start.
    rerender(
      <AlertItem
        alert={{ ...base, status: 'CLAIMED', claimedBy: 'op01', version: 4 }}
        user={op1}
        zoneName="Hotel Line"
        onCommandDone={done}
        onShowAsset={() => undefined} now={Date.now()}
      />,
    );
    await vi.waitFor(() => expect(screen.getByRole('button', { name: 'Resolve…' })).toHaveFocus());
    await user.keyboard('{Enter}');
    const note = screen.getByLabelText('Resolution note');
    expect(note).toHaveFocus();

    // An empty note is refused on the spot.
    await user.click(screen.getByRole('button', { name: 'Resolve alert' }));
    expect(screen.getByText('Enter a note saying how the alert was resolved.')).toBeInTheDocument();
    expect(note).toHaveFocus();

    // Escape cancels and returns to the Resolve button.
    await user.keyboard('{Escape}');
    await vi.waitFor(() => expect(screen.getByRole('button', { name: 'Resolve…' })).toHaveFocus());

    await user.keyboard('{Enter}');
    fetchMock.mockResolvedValueOnce(reply(200, { ...base, status: 'RESOLVED', resolvedBy: 'op01', resolutionNote: 'Escorted out' }));
    await user.type(screen.getByLabelText('Resolution note'), 'Escorted out');
    await user.click(screen.getByRole('button', { name: 'Resolve alert' }));
    await vi.waitFor(() => expect(done).toHaveBeenLastCalledWith('resolve', expect.objectContaining({ status: 'RESOLVED' }), 4));
    const [url, init] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/v1/alerts/42/resolve');
    expect(JSON.parse(String(init.body))).toEqual({ note: 'Escorted out' });
  });

  it('offers no commands to an operator on an alert someone else owns', () => {
    render(
      <AlertItem
        alert={{ ...base, status: 'CLAIMED', claimedBy: 'op07' }}
        user={op1}
        zoneName="Hotel Line"
        onCommandDone={() => undefined}
        onShowAsset={() => undefined} now={Date.now()}
      />,
    );
    expect(screen.getByText('Claimed by op07')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Claim|Release|Resolve/ })).toBeNull();
  });
});
