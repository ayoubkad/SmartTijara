import React from 'react';
import Image from 'next/image';
import type { ConversationChannel } from '@/lib/api';

/** Official platform assets are bundled locally; no account data goes to a third-party image host. */
export function PlatformLogo({ channel, size = 20 }: { channel: ConversationChannel; size?: number }) {
  return <Image src={`/platforms/${channel === 'INSTAGRAM' ? 'instagram' : 'whatsapp'}.svg`} width={size} height={size} alt="" aria-hidden="true" unoptimized />;
}
