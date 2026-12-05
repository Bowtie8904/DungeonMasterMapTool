import type { GameState, TextBoxState } from '../../protocol';
import { cssColor, withAlphaValue } from '../colors';

interface TextPart {
  text: string;
  size: number;
  color: string;
  w: number;
}

interface TextLine {
  parts: TextPart[];
  h: number;
}

export function drawTexts(ctx: CanvasRenderingContext2D, s: GameState): void {
  for (const box of s.texts ?? []) drawText(ctx, box);
}

/** A text box: rounded background and border, then its runs wrapped on spaces and centred vertically. */
function drawText(ctx: CanvasRenderingContext2D, box: TextBoxState): void {
  const pad = 12;
  const lineW = box.border && withAlphaValue(box.border) > 0 ? 6 : 0;
  ctx.save();
  ctx.beginPath();
  ctx.roundRect(box.x + lineW / 2, box.y + lineW / 2, box.width - lineW, box.height - lineW, 12);
  if (withAlphaValue(box.background) > 0) {
    ctx.fillStyle = cssColor(box.background);
    ctx.fill();
  }
  if (lineW > 0) {
    ctx.lineWidth = lineW;
    ctx.strokeStyle = cssColor(box.border);
    ctx.stroke();
  }
  ctx.beginPath();
  ctx.rect(box.x, box.y, box.width, box.height);
  ctx.clip();
  ctx.textBaseline = 'alphabetic';
  const lines = layoutLines(ctx, box, box.width - pad * 2);
  const total = lines.reduce((a, l) => a + (l.h || 0), 0);
  let y = box.y + pad + Math.max(0, (box.height - pad * 2 - total) / 2);
  for (const line of lines) {
    let px = box.x + pad;
    const h = line.h || 0;
    for (const p of line.parts) {
      ctx.font = `${p.size}px sans-serif`;
      ctx.fillStyle = cssColor(p.color);
      ctx.fillText(p.text, px, y + h * 0.8);
      px += p.w;
    }
    y += h;
  }
  ctx.restore();
}

/** Lays the runs out line by line, wrapping on spaces within the inner width. */
function layoutLines(ctx: CanvasRenderingContext2D, box: TextBoxState, inner: number): TextLine[] {
  const lines: TextLine[] = [];
  let cur: TextLine = { parts: [], h: 0 };
  let x = 0;
  const flush = (): void => {
    lines.push(cur);
    cur = { parts: [], h: 0 };
    x = 0;
  };
  for (const run of box.runs) {
    ctx.font = `${run.size}px sans-serif`;
    const paragraphs = run.text.split('\n');
    paragraphs.forEach((para, pi) => {
      if (pi > 0) flush();
      for (const word of para.split(/(?<= )/)) {
        const w = ctx.measureText(word).width;
        if (x + w > inner && x > 0) flush();
        cur.parts.push({ text: word, size: run.size, color: run.color, w });
        cur.h = Math.max(cur.h, run.size * 1.2);
        x += w;
      }
    });
  }
  flush();
  return lines;
}
