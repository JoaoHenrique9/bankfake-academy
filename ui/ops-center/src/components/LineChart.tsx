import { type KeyboardEvent, type PointerEvent, useEffect, useId, useRef, useState } from 'react';

export interface Series<T> {
  key: string;
  label: string;
  color: string;
  value: (point: T) => number | null;
}

const HEIGHT = 220;
const MARGIN = { top: 12, right: 12, bottom: 24, left: 52 };
const DEFAULT_WIDTH = 560;

// Próximo valor "redondo" (1, 2, 5 × 10^n) que cobre `max` em 4 divisões.
export function niceStep(max: number): number {
  const raw = Math.max(max, 1) / 4;
  const magnitude = 10 ** Math.floor(Math.log10(raw));
  const step = [1, 2, 5, 10].find((m) => m * magnitude >= raw) ?? 10;
  return step * magnitude;
}

export function LineChart<T>({
  title,
  points,
  series,
  x,
  formatX,
  formatY,
}: {
  title: string;
  points: T[];
  series: Series<T>[];
  x: (point: T) => number;
  formatX: (x: number) => string;
  formatY: (y: number) => string;
}) {
  const box = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(DEFAULT_WIDTH);
  const [hover, setHover] = useState<number | null>(null);
  const titleId = useId();

  useEffect(() => {
    const element = box.current;
    if (!element || typeof ResizeObserver === 'undefined') return undefined;
    const observer = new ResizeObserver(([entry]) => setWidth(Math.max(280, entry.contentRect.width)));
    observer.observe(element);
    return () => observer.disconnect();
  }, []);

  const values = points.flatMap((p) => series.map((s) => s.value(p) ?? 0));
  const step = niceStep(Math.max(0, ...values));
  const ticks = [0, 1, 2, 3, 4].map((i) => i * step);
  const yMax = step * 4;
  const x0 = points.length > 0 ? x(points[0]) : 0;
  const x1 = Math.max(points.length > 0 ? x(points[points.length - 1]) : 0, x0 + 10);
  const plotWidth = width - MARGIN.left - MARGIN.right;
  const plotHeight = HEIGHT - MARGIN.top - MARGIN.bottom;
  const px = (value: number) => MARGIN.left + ((value - x0) / (x1 - x0)) * plotWidth;
  const py = (value: number) => MARGIN.top + (1 - value / yMax) * plotHeight;

  // Segundos sem resposta (nulos) interrompem a linha em vez de virar zero.
  const path = (s: Series<T>) => {
    let drawing = false;
    return points
      .map((p) => {
        const value = s.value(p);
        if (value === null) {
          drawing = false;
          return '';
        }
        const command = `${drawing ? 'L' : 'M'}${px(x(p)).toFixed(1)},${py(value).toFixed(1)}`;
        drawing = true;
        return command;
      })
      .join('');
  };

  const onPointerMove = (event: PointerEvent<SVGSVGElement>) => {
    if (points.length === 0) return;
    const position = event.clientX - event.currentTarget.getBoundingClientRect().left;
    let nearest = 0;
    points.forEach((p, i) => {
      if (Math.abs(px(x(p)) - position) < Math.abs(px(x(points[nearest])) - position)) nearest = i;
    });
    setHover(nearest);
  };

  const onKeyDown = (event: KeyboardEvent) => {
    const delta = { ArrowLeft: -1, ArrowRight: 1 }[event.key];
    if (!delta || points.length === 0) return;
    event.preventDefault();
    setHover((i) => Math.min(points.length - 1, Math.max(0, (i ?? points.length - 1) + delta)));
  };

  const hovered = hover === null ? undefined : points[Math.min(hover, points.length - 1)];
  const show = (value: number | null) => (value === null ? '—' : formatY(value));

  return (
    <figure className="chart" aria-labelledby={titleId}>
      <figcaption id={titleId}>{title}</figcaption>
      <ul className="legend">
        {series.map((s) => (
          <li key={s.key}>
            <LineKey color={s.color} /> {s.label}
          </li>
        ))}
      </ul>
      <div className="chart-box" ref={box}>
        <svg
          width={width}
          height={HEIGHT}
          role="img"
          aria-label={`${title}. Use as setas para percorrer os pontos.`}
          tabIndex={0}
          onPointerMove={onPointerMove}
          onPointerLeave={() => setHover(null)}
          onKeyDown={onKeyDown}
          onBlur={() => setHover(null)}
        >
          {ticks.map((tick) => (
            <g key={tick}>
              <line className="grid" x1={MARGIN.left} x2={width - MARGIN.right} y1={py(tick)} y2={py(tick)} />
              <text className="axis" x={MARGIN.left - 8} y={py(tick) + 4} textAnchor="end">
                {formatY(tick)}
              </text>
            </g>
          ))}
          {[0, 0.5, 1].map((f) => (
            <text
              key={f}
              className="axis"
              x={MARGIN.left + f * plotWidth}
              y={HEIGHT - 6}
              textAnchor={f === 0 ? 'start' : f === 1 ? 'end' : 'middle'}
            >
              {formatX(x0 + f * (x1 - x0))}
            </text>
          ))}
          {hovered !== undefined && (
            <line
              className="crosshair"
              x1={px(x(hovered))}
              x2={px(x(hovered))}
              y1={MARGIN.top}
              y2={HEIGHT - MARGIN.bottom}
            />
          )}
          {series.map((s) => (
            <path key={s.key} className="line" d={path(s)} stroke={s.color} />
          ))}
          {hovered !== undefined &&
            series.map((s) => {
              const value = s.value(hovered);
              return value === null ? null : (
                <circle key={s.key} className="dot" cx={px(x(hovered))} cy={py(value)} r={4} fill={s.color} />
              );
            })}
        </svg>
        {hovered !== undefined && (
          <div
            className="tooltip"
            role="status"
            style={
              px(x(hovered)) > width / 2
                ? { right: width - px(x(hovered)) + 12 }
                : { left: px(x(hovered)) + 12 }
            }
          >
            <span className="muted">{formatX(x(hovered))}</span>
            {series.map((s) => (
              <span key={s.key}>
                <LineKey color={s.color} /> <strong>{show(s.value(hovered))}</strong> {s.label}
              </span>
            ))}
          </div>
        )}
      </div>
      <details>
        <summary>Ver em tabela</summary>
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Tempo</th>
                {series.map((s) => (
                  <th key={s.key}>{s.label}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {[...points].reverse().map((p) => (
                <tr key={x(p)}>
                  <td>{formatX(x(p))}</td>
                  {series.map((s) => (
                    <td key={s.key}>{show(s.value(p))}</td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </details>
    </figure>
  );
}

function LineKey({ color }: { color: string }) {
  return <span className="line-key" style={{ background: color }} aria-hidden="true" />;
}
