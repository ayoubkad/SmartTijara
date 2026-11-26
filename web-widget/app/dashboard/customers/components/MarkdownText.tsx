import React from 'react';

interface MarkdownTextProps {
  content: string;
  /** Kept for existing callers; the browser determines direction from each block. */
  isRtl?: boolean;
}

// Recognize explicit formatting syntax only. Plain product names, prices, phone
// numbers, URLs and mixed-language prose remain their original text nodes.
const INLINE_MARKDOWN = /\*\*[^*\n]+\*\*|`[^`\n]+`|(?<!\S)\*[^*\n]+\*|(?<!\S)_[^_\n]+_/g;
const LIST_ITEM = /^[\t ]*[-*][\t ]+(.*)$/;

function renderInline(text: string): React.ReactNode {
  const nodes: React.ReactNode[] = [];
  let cursor = 0;
  for (const match of text.matchAll(INLINE_MARKDOWN)) {
    const index = match.index!;
    if (index > cursor) nodes.push(text.slice(cursor, index));
    const token = match[0];
    if (token.startsWith('**')) {
      nodes.push(<strong key={index} className="font-semibold">{token.slice(2, -2)}</strong>);
    } else if (token.startsWith('`')) {
      nodes.push(<code key={index} dir="auto" className="rounded bg-black/5 px-1 py-0.5 text-sm font-mono [unicode-bidi:isolate]">{token.slice(1, -1)}</code>);
    } else {
      nodes.push(<em key={index}>{token.slice(1, -1)}</em>);
    }
    cursor = index + token.length;
  }
  if (cursor < text.length) nodes.push(text.slice(cursor));
  return nodes;
}

export function MarkdownText({ content }: MarkdownTextProps) {
  if (!content) return null;

  const lines = content.split('\n');
  const hasFormatting = lines.some(line => LIST_ITEM.test(line)) || [...content.matchAll(INLINE_MARKDOWN)].length > 0;
  const proseClass = 'min-w-0 whitespace-pre-wrap break-words text-start [overflow-wrap:anywhere] [unicode-bidi:plaintext]';

  // Native bidi processing keeps historical plain messages intact, including
  // their spaces, newlines, punctuation and Latin product names inside Arabic.
  if (!hasFormatting) return <div dir="auto" className={proseClass}>{content}</div>;

  const blocks: React.ReactNode[] = [];
  let list: React.ReactNode[] = [];
  const flushList = () => {
    if (!list.length) return;
    blocks.push(<ul key={`list-${blocks.length}`} className="my-1 space-y-1 list-disc list-inside">{list}</ul>);
    list = [];
  };

  lines.forEach((line, index) => {
    const item = line.match(LIST_ITEM);
    if (item) {
      list.push(<li key={index} dir="auto" className={proseClass}>{renderInline(item[1])}</li>);
      return;
    }
    flushList();
    blocks.push(line.length
      ? <div key={index} dir="auto" className={proseClass}>{renderInline(line)}</div>
      : <div key={index} className="h-2" aria-hidden="true" />);
  });
  flushList();

  return <div dir="auto" className="min-w-0 space-y-0.5">{blocks}</div>;
}
