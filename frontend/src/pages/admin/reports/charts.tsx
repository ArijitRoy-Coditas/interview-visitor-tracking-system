import { Box, Typography, useTheme } from '@mui/material';

/**
 * Three small, dependency-free charts. Single-hue marks in the theme's primary colour (a second series uses the warning colour AND a dashed
 * line), thin marks, a quiet grid, the value of every mark available as text (list items, aria-labels, a table behind "Show as table").
 */

/** 0..max with round tick values: 7 -> 8, 23 -> 25, 130 -> 150. */
export function niceMax(v: number): number {
  if (v <= 4) return Math.max(v, 1);
  const pow = 10 ** Math.floor(Math.log10(v));
  for (const m of [1, 2, 2.5, 5, 10]) if (v <= m * pow) return m * pow;
  return 10 * pow;
}

export interface BarItem { label: string; value: number; text?: string }

/** Horizontal bars as a list: the number is always written next to its bar. */
export function BarChart({ label, items, empty = 'No data in this range.' }: { label: string; items: BarItem[]; empty?: string }) {
  const theme = useTheme();
  const max = Math.max(1, ...items.map((i) => i.value));
  if (items.length === 0 || items.every((i) => i.value === 0)) return <Typography color="text.secondary">{empty}</Typography>;
  return (
    <Box component="ul" aria-label={label} sx={{ listStyle: 'none', m: 0, p: 0, display: 'grid', gap: 1 }}>
      {items.map((i) => (
        <Box component="li" key={i.label} title={`${i.label}: ${i.text ?? i.value}`} sx={{ display: 'grid', gridTemplateColumns: { xs: '110px 1fr 48px', sm: '180px 1fr 56px' }, alignItems: 'center', gap: 1 }}>
          <Typography variant="body2" noWrap>{i.label}</Typography>
          <Box aria-hidden sx={{ height: 10, bgcolor: 'action.hover', borderRadius: '0 4px 4px 0' }}>
            <Box sx={{ height: '100%', width: `${(i.value / max) * 100}%`, bgcolor: theme.palette.primary.main, borderRadius: '0 4px 4px 0' }} />
          </Box>
          <Typography variant="body2" sx={{ textAlign: 'right', fontVariantNumeric: 'tabular-nums' }}>{i.text ?? i.value}</Typography>
        </Box>
      ))}
    </Box>
  );
}

/** Vertical columns, one per label (check-ins per hour of day). */
export function ColumnChart({ label, values, labels, unit }: { label: string; values: number[]; labels: string[]; unit: string }) {
  const theme = useTheme();
  const top = niceMax(Math.max(0, ...values));
  if (values.every((v) => v === 0)) return <Typography color="text.secondary">No data in this range.</Typography>;
  return (
    <Box role="group" aria-label={label}>
      <Box sx={{ display: 'flex', alignItems: 'flex-end', gap: '2px', height: 120, borderBottom: 1, borderColor: 'divider' }}>
        {values.map((v, i) => (
          <Box key={labels[i]} role="img" aria-label={`${labels[i]}: ${v} ${unit}`} title={`${labels[i]}: ${v} ${unit}`}
            sx={{ flex: 1, height: `${(v / top) * 100}%`, minHeight: v > 0 ? 2 : 0, bgcolor: theme.palette.primary.main, borderRadius: '3px 3px 0 0' }} />
        ))}
      </Box>
      <Box aria-hidden sx={{ display: 'flex', gap: '2px', mt: 0.5 }}>
        {labels.map((l, i) => <Typography key={l} variant="caption" color="text.secondary" sx={{ flex: 1, textAlign: 'center', visibility: i % 3 === 0 ? 'visible' : 'hidden', fontSize: 10 }}>{l.slice(0, 2)}</Typography>)}
      </Box>
      <Typography variant="caption" color="text.secondary">Tallest column: {top} {unit}. Hour of day, company time zone.</Typography>
    </Box>
  );
}

export interface Series { name: string; values: number[]; dashed?: boolean; color: string }

/** Lines over a date axis, one point per day. Every point has a tooltip; the legend names each series by colour AND line style. */
export function LineChart({ label, dates, series }: { label: string; dates: string[]; series: Series[] }) {
  const W = 960, H = 260, L = 40, R = 16, T = 12, B = 30;
  const top = niceMax(Math.max(0, ...series.flatMap((s) => s.values)));
  const x = (i: number) => L + (dates.length <= 1 ? (W - L - R) / 2 : (i / (dates.length - 1)) * (W - L - R));
  const y = (v: number) => T + (1 - v / top) * (H - T - B);
  const ticks = [0, top / 2, top];
  const labelIdx = new Set([0, dates.length - 1, Math.floor((dates.length - 1) / 2)]);
  if (series.every((s) => s.values.every((v) => v === 0))) return <Typography color="text.secondary">No data in this range.</Typography>;
  return (
    <Box>
      {/* on a phone the chart keeps a readable size and scrolls sideways; the scroll area is a labelled region reachable by keyboard */}
      <Box tabIndex={0} role="region" aria-label={`Chart: ${label}`} sx={{ overflowX: 'auto' }}>
      <Box component="svg" viewBox={`0 0 ${W} ${H}`} role="img" aria-label={label} sx={{ width: '100%', minWidth: 560, height: 'auto', display: 'block' }}>
        {ticks.map((t) => (
          <g key={t}>
            <line x1={L} x2={W - R} y1={y(t)} y2={y(t)} stroke="#d0d5dd" strokeWidth={t === 0 ? 1.5 : 1} />
            <text x={L - 6} y={y(t) + 4} textAnchor="end" fontSize="11" fill="#475467">{Number.isInteger(t) ? t : t.toFixed(1)}</text>
          </g>
        ))}
        {dates.map((d, i) => labelIdx.has(i) && <text key={d} x={x(i)} y={H - 8} textAnchor={i === 0 ? 'start' : i === dates.length - 1 ? 'end' : 'middle'} fontSize="11" fill="#475467">{d.slice(5)}</text>)}
        {series.map((s) => (
          <g key={s.name}>
            <polyline fill="none" stroke={s.color} strokeWidth={2} strokeDasharray={s.dashed ? '6 4' : undefined} strokeLinejoin="round" points={s.values.map((v, i) => `${x(i)},${y(v)}`).join(' ')} />
            {s.values.map((v, i) => (
              <circle key={dates[i]} cx={x(i)} cy={y(v)} r={dates.length > 60 ? 3 : 4} fill={dates.length > 31 ? 'transparent' : s.color} stroke={dates.length > 31 ? 'none' : '#fff'} strokeWidth={2} pointerEvents="all">
                <title>{`${dates[i]} · ${s.name}: ${v}`}</title>
              </circle>
            ))}
          </g>
        ))}
      </Box>
      </Box>
      <Box component="ul" aria-label="Legend" sx={{ listStyle: 'none', m: 0, mt: 1, p: 0, display: 'flex', gap: 3, flexWrap: 'wrap' }}>
        {series.map((s) => (
          <Box component="li" key={s.name} sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
            <svg width="28" height="8" aria-hidden><line x1="0" x2="28" y1="4" y2="4" stroke={s.color} strokeWidth="2" strokeDasharray={s.dashed ? '6 4' : undefined} /></svg>
            <Typography variant="body2">{s.name}</Typography>
          </Box>
        ))}
      </Box>
    </Box>
  );
}
