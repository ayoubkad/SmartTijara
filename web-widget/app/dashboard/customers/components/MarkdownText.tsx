import React from 'react';

interface MarkdownTextProps {
  content: string;
  isRtl?: boolean;
}

const PHONE_REGEX = /^(?:\+\d{1,4}[\s.-]?)?(?:0[5-7](?:[\s.-]?\d{2}){4}|\+\d{1,4}(?:[\s.-]?\d{2,4}){2,})$/;
const ORDER_REGEX = /^(?:#(?:CMD-)?\d+|CMD-\d+|ORD-\d+|(?:N°|n°)\s*\d+)$/i;
const PRICE_REGEX = /^\d+(?:[\s.,]\d+)*\s*(?:MAD|DH|Dhs|EUR|USD|€|\$|dirhams?|درهم)$/i;
const MODEL_REGEX = /^[A-Za-z0-9]+(?:[-/][A-Za-z0-9]+)+$/;

/**
 * Isolates mixed content tokens (phones, order IDs, prices, model numbers, and Latin product names)
 * within text, using explicit LTR isolation for numbers and bdi for bidirectional stability.
 */
function isolateMixedContent(text: string, isRtl?: boolean): React.ReactNode[] {
  if (!text) return [];

  // If in RTL mode, also capture runs of Latin words/products so they don't perturb Arabic flow.
  const tokenRegex = isRtl
    ? /((?:\+\d{1,4}[\s.-]?)?(?:0[5-7](?:[\s.-]?\d{2}){4}|\+\d{1,4}(?:[\s.-]?\d{2,4}){2,})|#(?:CMD-)?\d+|CMD-\d+|ORD-\d+|(?:N°|n°)\s*\d+|\d+(?:[\s.,]\d+)*\s*(?:MAD|DH|Dhs|EUR|USD|€|\$|dirhams?|درهم)|[A-Za-z0-9]+(?:[-/][A-Za-z0-9]+)+|[A-Za-z][A-Za-z0-9&+'’.-]*(?:\s+[A-Za-z0-9&+'’.-]+)*)/gi
    : /((?:\+\d{1,4}[\s.-]?)?(?:0[5-7](?:[\s.-]?\d{2}){4}|\+\d{1,4}(?:[\s.-]?\d{2,4}){2,})|#(?:CMD-)?\d+|CMD-\d+|ORD-\d+|(?:N°|n°)\s*\d+|\d+(?:[\s.,]\d+)*\s*(?:MAD|DH|Dhs|EUR|USD|€|\$|dirhams?|درهم)|[A-Za-z0-9]+(?:[-/][A-Za-z0-9]+)+)/gi;

  const parts = text.split(tokenRegex);

  return parts.map((part, idx) => {
    if (!part) return null;

    if (PHONE_REGEX.test(part)) {
      return (
        <bdi key={idx} dir="ltr" className="inline-block font-mono unicode-isolate">
          {part}
        </bdi>
      );
    }
    if (ORDER_REGEX.test(part)) {
      return (
        <bdi key={idx} dir="ltr" className="inline-block font-semibold unicode-isolate">
          {part}
        </bdi>
      );
    }
    if (PRICE_REGEX.test(part)) {
      return (
        <bdi key={idx} dir="ltr" className="inline-block font-medium tabular-nums unicode-isolate">
          {part}
        </bdi>
      );
    }
    if (MODEL_REGEX.test(part)) {
      return (
        <bdi key={idx} dir="ltr" className="inline-block font-mono unicode-isolate">
          {part}
        </bdi>
      );
    }
    if (isRtl && /[A-Za-z]/.test(part)) {
      return (
        <bdi key={idx} dir="auto" className="unicode-isolate">
          {part}
        </bdi>
      );
    }

    return part;
  });
}

/**
 * Parses inline formatting (**bold**, *italic*, `code`) into pure React elements.
 * 100% safe: No dangerouslySetInnerHTML, completely immune to XSS.
 */
function renderInline(text: string, isRtl?: boolean): React.ReactNode[] {
  // Regex matches:
  // 1. **bold**
  // 2. `code`
  // 3. *italic* or _italic_
  const tokenRegex = /(\*\*[^*]+\*\*|`[^`]+`|\*[^*]+\*|_[^_]+_)/g;
  const parts = text.split(tokenRegex);

  return parts.map((part, index) => {
    if (part.startsWith('**') && part.endsWith('**') && part.length >= 4) {
      const inner = part.slice(2, -2);
      return (
        <strong key={index} className="font-bold">
          <bdi dir="auto">{isolateMixedContent(inner, isRtl)}</bdi>
        </strong>
      );
    }
    if (part.startsWith('`') && part.endsWith('`') && part.length >= 2) {
      const inner = part.slice(1, -1);
      return (
        <code key={index} dir="ltr" className="rounded bg-black/10 px-1 py-0.5 text-xs font-mono">
          {inner}
        </code>
      );
    }
    if (
      (part.startsWith('*') && part.endsWith('*') && part.length >= 2) ||
      (part.startsWith('_') && part.endsWith('_') && part.length >= 2)
    ) {
      const inner = part.slice(1, -1);
      return (
        <em key={index} className="italic">
          <bdi dir="auto">{isolateMixedContent(inner, isRtl)}</bdi>
        </em>
      );
    }
    return <React.Fragment key={index}>{isolateMixedContent(part, isRtl)}</React.Fragment>;
  });
}

export function MarkdownText({ content, isRtl }: MarkdownTextProps) {
  if (!content) return null;

  const lines = content.split('\n');
  const blocks: React.ReactNode[] = [];
  let currentListItems: React.ReactNode[] = [];

  const flushList = () => {
    if (currentListItems.length > 0) {
      blocks.push(
        <ul
          key={`ul-${blocks.length}`}
          dir="auto"
          className="my-1.5 space-y-1 list-disc list-inside"
        >
          {currentListItems}
        </ul>
      );
      currentListItems = [];
    }
  };

  lines.forEach((line, lineIdx) => {
    const trimmed = line.trim();
    // Check if line is a bullet item (* or -)
    const bulletMatch = trimmed.match(/^[-*]\s+(.*)$/);

    if (bulletMatch) {
      const itemText = bulletMatch[1];
      currentListItems.push(
        <li key={`li-${lineIdx}`} dir="auto" className="leading-relaxed">
          {renderInline(itemText, isRtl)}
        </li>
      );
    } else {
      flushList();
      if (trimmed === '') {
        // Empty line -> vertical spacer
        blocks.push(<div key={`space-${lineIdx}`} className="h-2" />);
      } else {
        blocks.push(
          <div
            key={`p-${lineIdx}`}
            dir="auto"
            className={`leading-relaxed ${isRtl ? 'text-right' : 'text-left'}`}
          >
            {renderInline(line, isRtl)}
          </div>
        );
      }
    }
  });

  flushList();

  return <div className="space-y-0.5">{blocks}</div>;
}
