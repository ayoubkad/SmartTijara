import React from 'react';

interface MarkdownTextProps {
  content: string;
  isRtl?: boolean;
}

/**
 * Parses inline formatting (**bold**, *italic*, `code`) into pure React elements.
 * 100% safe: No dangerouslySetInnerHTML, completely immune to XSS.
 */
function renderInline(text: string): React.ReactNode[] {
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
          <bdi dir="auto">{inner}</bdi>
        </strong>
      );
    }
    if (part.startsWith('`') && part.endsWith('`') && part.length >= 2) {
      const inner = part.slice(1, -1);
      return (
        <code key={index} className="rounded bg-black/10 px-1 py-0.5 text-xs font-mono">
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
          <bdi dir="auto">{inner}</bdi>
        </em>
      );
    }
    return <React.Fragment key={index}>{part}</React.Fragment>;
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
          {renderInline(itemText)}
        </li>
      );
    } else {
      flushList();
      if (trimmed === '') {
        // Empty line -> vertical spacer
        blocks.push(<div key={`space-${lineIdx}`} className="h-2" />);
      } else {
        blocks.push(
          <div key={`p-${lineIdx}`} dir={isRtl ? 'rtl' : 'ltr'} className="leading-relaxed">
            {renderInline(line)}
          </div>
        );
      }
    }
  });

  flushList();

  return <div className="space-y-0.5">{blocks}</div>;
}
