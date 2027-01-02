import { Fragment, type ReactNode } from 'react';

function renderInline(text: string): ReactNode[] {
  const tokens = text.split(/(\*\*[^*]+\*\*|`[^`]+`)/g);
  return tokens.map((token, idx) => {
    if (token.startsWith('**') && token.endsWith('**') && token.length > 4) {
      return <strong key={idx}>{token.slice(2, -2)}</strong>;
    }
    if (token.startsWith('`') && token.endsWith('`') && token.length > 2) {
      return (
        <code
          key={idx}
          style={{
            background: '#f4f4f5',
            border: '1px solid #e4e4e7',
            borderRadius: 4,
            padding: '1px 5px',
            fontSize: '0.9em',
            fontFamily: 'ui-monospace, SFMono-Regular, Menlo, monospace',
          }}
        >
          {token.slice(1, -1)}
        </code>
      );
    }
    return <Fragment key={idx}>{token}</Fragment>;
  });
}

function isTableSeparator(line: string): boolean {
  return /^\|?[\s:-]+(\|[\s:-]+)+\|?$/.test(line.trim());
}

function splitTableRow(line: string): string[] {
  return line
    .trim()
    .replace(/^\|/, '')
    .replace(/\|$/, '')
    .split('|')
    .map((cell) => cell.trim());
}

/**
 * Lightweight zero-dependency Markdown renderer (pure JSX, no innerHTML)
 * covering headings, paragraphs, lists, bold, inline code and GFM tables.
 */
export function AgentMarkdown({ content }: { content: string }) {
  const lines = content.replace(/\r\n/g, '\n').split('\n');
  const blocks: ReactNode[] = [];
  let i = 0;

  while (i < lines.length) {
    const line = lines[i];
    const trimmed = line.trim();

    if (!trimmed) {
      i += 1;
      continue;
    }

    // Headings
    const headingMatch = trimmed.match(/^(#{1,4})\s+(.+)$/);
    if (headingMatch) {
      const level = headingMatch[1].length;
      const fontSize = level === 1 ? 18 : level === 2 ? 16 : level === 3 ? 14.5 : 13.5;
      blocks.push(
        <div
          key={`h-${i}`}
          style={{
            fontSize,
            fontWeight: 650,
            color: '#0a0a0a',
            marginTop: blocks.length === 0 ? 0 : 12,
            marginBottom: 6,
            lineHeight: 1.4,
          }}
        >
          {renderInline(headingMatch[2])}
        </div>,
      );
      i += 1;
      continue;
    }

    // GFM Table
    if (trimmed.includes('|') && i + 1 < lines.length && isTableSeparator(lines[i + 1])) {
      const headers = splitTableRow(trimmed);
      i += 2;
      const rows: string[][] = [];
      while (i < lines.length && lines[i].trim().includes('|')) {
        rows.push(splitTableRow(lines[i].trim()));
        i += 1;
      }
      blocks.push(
        <div key={`t-${i}`} style={{ overflowX: 'auto', marginBlock: 8 }}>
          <table
            style={{
              width: '100%',
              borderCollapse: 'collapse',
              fontSize: 12.5,
              border: '1px solid #e4e4e7',
              fontVariantNumeric: 'tabular-nums',
            }}
          >
            <thead>
              <tr style={{ background: '#fafafa' }}>
                {headers.map((header, idx) => (
                  <th
                    key={idx}
                    style={{
                      textAlign: 'left',
                      padding: '7px 10px',
                      borderBottom: '1px solid #e4e4e7',
                      fontWeight: 600,
                      color: '#18181b',
                      whiteSpace: 'nowrap',
                    }}
                  >
                    {renderInline(header)}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {rows.map((row, rIdx) => (
                <tr key={rIdx} style={{ borderBottom: rIdx === rows.length - 1 ? 'none' : '1px solid #f4f4f5' }}>
                  {headers.map((_, cIdx) => (
                    <td key={cIdx} style={{ padding: '7px 10px', color: '#27272a' }}>
                      {renderInline(row[cIdx] ?? '')}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>,
      );
      continue;
    }

    // Ordered list
    if (/^\d+\.\s+/.test(trimmed)) {
      const items: string[] = [];
      while (i < lines.length && /^\d+\.\s+/.test(lines[i].trim())) {
        items.push(lines[i].trim().replace(/^\d+\.\s+/, ''));
        i += 1;
      }
      blocks.push(
        <ol key={`ol-${i}`} style={{ margin: '4px 0 8px', paddingInlineStart: 20, lineHeight: 1.65 }}>
          {items.map((item, idx) => (
            <li key={idx} style={{ marginBottom: 4 }}>
              {renderInline(item)}
            </li>
          ))}
        </ol>,
      );
      continue;
    }

    // Unordered list
    if (/^[-*]\s+/.test(trimmed)) {
      const items: string[] = [];
      while (i < lines.length && /^[-*]\s+/.test(lines[i].trim())) {
        items.push(lines[i].trim().replace(/^[-*]\s+/, ''));
        i += 1;
      }
      blocks.push(
        <ul key={`ul-${i}`} style={{ margin: '4px 0 8px', paddingInlineStart: 20, lineHeight: 1.65 }}>
          {items.map((item, idx) => (
            <li key={idx} style={{ marginBottom: 4 }}>
              {renderInline(item)}
            </li>
          ))}
        </ul>,
      );
      continue;
    }

    // Paragraph
    const paraLines: string[] = [];
    while (
      i < lines.length &&
      lines[i].trim() &&
      !/^(#{1,4})\s+/.test(lines[i].trim()) &&
      !/^\d+\.\s+/.test(lines[i].trim()) &&
      !/^[-*]\s+/.test(lines[i].trim()) &&
      !(lines[i].trim().includes('|') && i + 1 < lines.length && isTableSeparator(lines[i + 1]))
    ) {
      paraLines.push(lines[i].trim());
      i += 1;
    }
    blocks.push(
      <p key={`p-${i}`} style={{ margin: '4px 0 8px', lineHeight: 1.7, color: '#18181b' }}>
        {renderInline(paraLines.join(' '))}
      </p>,
    );
  }

  return <div style={{ fontSize: 13.5, wordBreak: 'break-word' }}>{blocks}</div>;
}
