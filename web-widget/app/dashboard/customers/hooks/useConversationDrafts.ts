'use client';

import { useCallback, useEffect, useRef, useState } from 'react';

/** Drafts stay in this seller session's memory; switching inboxes never persists private text. */
export function useConversationDrafts(conversationId: string | null, sessionKey: string) {
  const [drafts, setDrafts] = useState<Record<string, string>>({});
  const draftsRef = useRef(drafts);
  const sessionKeyRef = useRef(sessionKey);
  if (sessionKeyRef.current !== sessionKey) {
    draftsRef.current = {};
    sessionKeyRef.current = sessionKey;
  }
  useEffect(() => { setDrafts({}); }, [sessionKey]);
  const setDraftFor = useCallback((id: string, value: string) => {
    const next = { ...draftsRef.current, [id]: value };
    draftsRef.current = next;
    setDrafts(next);
  }, []);
  const setDraft = useCallback((value: string) => {
    if (conversationId) setDraftFor(conversationId, value);
  }, [conversationId, setDraftFor]);
  const restoreDraft = useCallback((id: string, value: string) => {
    // Do not overwrite text typed while a send was in flight.
    if (!draftsRef.current[id]) setDraftFor(id, value);
  }, [setDraftFor]);
  return { draft: conversationId ? draftsRef.current[conversationId] ?? '' : '', setDraft, restoreDraft };
}
