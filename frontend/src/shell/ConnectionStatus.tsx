import type { LinkState } from '../live/liveConnection';
import { useNow } from '../live/hooks';
import { formatAgo, formatTimeUtc } from '../util/format';

const LABEL: Record<LinkState['status'], string> = {
  connecting: 'Connecting',
  syncing: 'Catching up',
  live: 'Live',
  interrupted: 'Updates interrupted',
};

/** Compact indicator for the header. Text, not only colour. */
export function ConnectionPill({ state }: { state: LinkState }) {
  return (
    <span className={`pill pill--${state.status}`} title={state.instance ? `Served by ${state.instance}` : undefined}>
      <span className="pill__dot" aria-hidden="true" />
      {LABEL[state.status]}
    </span>
  );
}

/**
 * Shown whenever the console is not live, so an operator never mistakes a frozen picture for a
 * quiet one. The announced text changes only with the state; the ticking counters are hidden from
 * screen readers so they are not read out every second.
 */
export function ConnectionBanner({ state }: { state: LinkState }) {
  const now = useNow(1000);
  const visible = state.status !== 'live';
  const since = formatTimeUtc(new Date(state.since).toISOString());
  let text = '';
  if (state.status === 'connecting') {
    text = 'Connecting to live updates…';
  } else if (state.status === 'syncing') {
    text = `Connection restored. Reloading the current picture (updates stopped at ${since}).`;
  } else if (state.status === 'interrupted') {
    text = `Live updates interrupted at ${since}. The map and alerts are not current.`;
  }
  const retryIn = state.nextRetryAt ? Math.max(0, state.nextRetryAt - now) : null;
  // The region stays in the page so that its text changing is announced.
  return (
    <div className={visible ? `banner banner--${state.status}` : 'banner banner--hidden'} role="status">
      {visible ? <span>{text}</span> : null}
      {state.status === 'interrupted' ? (
        <span aria-hidden="true" className="banner__retry">
          {' '}
          {formatAgo(now - state.since)} ago.{retryIn !== null ? ` Retrying in ${Math.ceil(retryIn / 1000)} s.` : ''}
        </span>
      ) : null}
    </div>
  );
}
