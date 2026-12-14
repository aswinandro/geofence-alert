import { useEffect, useId, useRef, useState, type FormEvent, type KeyboardEvent } from 'react';

import type { Alert, User } from '../api/types';
import { formatUtc, formatWaited } from '../util/format';
import {
  allowedCommands,
  claimAlert,
  describeFailure,
  NOTE_MAX,
  noteLength,
  releaseAlert,
  resolveAlert,
  type AlertCommand,
} from './alertCommands';
import { AuditTrail } from './AuditTrail';

export interface AlertItemProps {
  alert: Alert & { version: number };
  user: User;
  zoneName: string;
  /** A command succeeded: the server's answer, to show until the live update arrives. */
  onCommandDone: (command: AlertCommand, result: Alert, baseVersion: number) => void;
  onShowAsset: (assetId: string) => void;
  /** Current time, from one clock shared by the whole list (not a timer per alert). */
  now: number;
}

function statusText(alert: Alert, user: User): string {
  switch (alert.status) {
    case 'OPEN':
      return 'Open';
    case 'CLAIMED':
      return alert.claimedBy === user.username ? 'Claimed by you' : `Claimed by ${alert.claimedBy ?? 'unknown'}`;
    case 'RESOLVED':
      return `Resolved by ${alert.resolvedBy === user.username ? 'you' : (alert.resolvedBy ?? 'unknown')}`;
  }
}

/** One alert with its commands. Fully keyboard operable; focus never falls back to the page start. */
export function AlertItem({ alert, user, zoneName, onCommandDone, onShowAsset, now }: AlertItemProps) {
  const [busy, setBusy] = useState<AlertCommand | null>(null);
  const [failure, setFailure] = useState<string | null>(null);
  const [resolving, setResolving] = useState(false);
  const [note, setNote] = useState('');
  const [noteError, setNoteError] = useState<string | null>(null);
  const [historyOpen, setHistoryOpen] = useState(false);
  const [focusNext, setFocusNext] = useState<AlertCommand | 'note' | 'failure' | null>(null);
  const buttons = useRef<Partial<Record<AlertCommand, HTMLButtonElement | null>>>({});
  const noteRef = useRef<HTMLTextAreaElement>(null);
  const failureRef = useRef<HTMLParagraphElement>(null);
  const id = useId();
  const titleId = `${id}-title`;
  const noteId = `${id}-note`;
  const noteHelpId = `${id}-note-help`;

  const commands = allowedCommands(alert, user);
  const canResolve = commands.includes('resolve');

  // Move focus to the control that now makes sense (the old button may have disappeared).
  useEffect(() => {
    if (focusNext === null) return;
    const target =
      focusNext === 'note' ? noteRef.current : focusNext === 'failure' ? failureRef.current : buttons.current[focusNext];
    if (target) {
      target.focus();
      setFocusNext(null);
    }
  }, [focusNext, alert.status, alert.claimedBy, resolving, failure]);

  // If someone else changes the alert so that resolving no longer applies, close the form.
  useEffect(() => {
    if (resolving && !canResolve) {
      setResolving(false);
    }
  }, [resolving, canResolve]);

  async function run(command: AlertCommand, action: () => Promise<Alert>, after: AlertCommand | null): Promise<void> {
    setBusy(command);
    setFailure(null);
    try {
      const result = await action();
      onCommandDone(command, result, alert.version);
      setFocusNext(after);
      if (command === 'resolve') {
        setResolving(false);
        setNote('');
      }
    } catch (e) {
      setFailure(describeFailure(e, command, alert));
      // The button pressed may be gone (the alert changed under us): keep focus on the explanation.
      setFocusNext('failure');
    } finally {
      setBusy(null);
    }
  }

  function submitResolve(event: FormEvent): void {
    event.preventDefault();
    const length = noteLength(note.trim());
    if (length === 0) {
      setNoteError('Enter a note saying how the alert was resolved.');
      noteRef.current?.focus();
      return;
    }
    if (noteLength(note) > NOTE_MAX) {
      setNoteError(`The note is too long: at most ${NOTE_MAX} characters.`);
      noteRef.current?.focus();
      return;
    }
    setNoteError(null);
    void run('resolve', () => resolveAlert(alert.alertId, note), null);
  }

  function cancelResolve(): void {
    setResolving(false);
    setNoteError(null);
    setFocusNext('resolve');
  }

  function onFormKeyDown(event: KeyboardEvent): void {
    if (event.key === 'Escape') {
      event.stopPropagation();
      cancelResolve();
    }
  }

  const length = noteLength(note);

  return (
    <article className={`alert alert--${alert.status.toLowerCase()}`} aria-labelledby={titleId} aria-busy={busy !== null}>
      <h3 id={titleId} className="alert__title">
        <span className="alert__id">#{alert.alertId}</span> {alert.assetId} in {zoneName}
      </h3>
      <p className="alert__meta">
        <span className={`badge badge--${alert.status.toLowerCase()}`}>{statusText(alert, user)}</span>{' '}
        <span>
          opened <time dateTime={alert.openedAt}>{formatUtc(alert.openedAt)}</time>
        </span>
        <span className="alert__waited"> · {formatWaited(now - Date.parse(alert.openedAt))}</span>
      </p>
      {alert.status === 'RESOLVED' && alert.resolutionNote ? <p className="alert__note">Note: {alert.resolutionNote}</p> : null}

      <div className="alert__actions">
        <button type="button" className="button button--quiet" onClick={() => onShowAsset(alert.assetId)}>
          Show {alert.assetId}
        </button>
        {commands.includes('claim') ? (
          <button
            type="button"
            className="button button--primary"
            ref={(el) => {
              buttons.current.claim = el;
            }}
            disabled={busy !== null}
            onClick={() => void run('claim', () => claimAlert(alert.alertId), 'resolve')}
          >
            {busy === 'claim' ? 'Claiming…' : 'Claim'}
          </button>
        ) : null}
        {commands.includes('resolve') && !resolving ? (
          <button
            type="button"
            className="button button--primary"
            ref={(el) => {
              buttons.current.resolve = el;
            }}
            disabled={busy !== null}
            onClick={() => {
              setResolving(true);
              setFocusNext('note');
            }}
          >
            Resolve…
          </button>
        ) : null}
        {commands.includes('release') ? (
          <button
            type="button"
            className="button"
            ref={(el) => {
              buttons.current.release = el;
            }}
            disabled={busy !== null}
            onClick={() => void run('release', () => releaseAlert(alert.alertId), 'claim')}
          >
            {busy === 'release' ? 'Releasing…' : 'Release'}
          </button>
        ) : null}
        <button
          type="button"
          className="button button--quiet"
          aria-expanded={historyOpen}
          onClick={() => setHistoryOpen((open) => !open)}
        >
          History
        </button>
      </div>

      {resolving ? (
        <form className="resolve" onSubmit={submitResolve} onKeyDown={onFormKeyDown} noValidate>
          <label htmlFor={noteId}>Resolution note</label>
          <textarea
            id={noteId}
            ref={noteRef}
            value={note}
            rows={3}
            aria-describedby={noteHelpId}
            aria-invalid={noteError !== null}
            onChange={(e) => setNote(e.target.value)}
          />
          <p id={noteHelpId} className={noteError ? 'field-error' : 'field-help'}>
            {noteError ?? `${length} of ${NOTE_MAX} characters. Escape cancels.`}
          </p>
          <div className="alert__actions">
            <button type="submit" className="button button--primary" disabled={busy !== null}>
              {busy === 'resolve' ? 'Resolving…' : 'Resolve alert'}
            </button>
            <button type="button" className="button" onClick={cancelResolve}>
              Cancel
            </button>
          </div>
        </form>
      ) : null}

      {failure ? (
        <p className="alert__failure" role="alert" ref={failureRef} tabIndex={-1}>
          {failure}
        </p>
      ) : null}

      {historyOpen ? <AuditTrail alertId={alert.alertId} version={alert.version} /> : null}
    </article>
  );
}

