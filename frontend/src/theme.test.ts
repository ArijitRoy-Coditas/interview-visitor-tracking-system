import { theme } from './theme';

/** WCAG relative luminance and contrast ratio of two #rrggbb colours. */
function luminance(color: string): number {
  const hex = /^#[0-9a-f]{3}$/i.test(color) ? '#' + [...color.slice(1)].map((c) => c + c).join('') : color; // "#fff" -> "#ffffff"
  if (!/^#[0-9a-f]{6}$/i.test(hex)) throw new Error(`not a hex colour: ${color}`);
  const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255).map((c) => (c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4));
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}
export const contrast = (a: string, b: string) => { const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x); return (hi + 0.05) / (lo + 0.05); };

describe('theme', () => {
  it('computes contrast like WCAG does (black on white is 21:1)', () => {
    expect(contrast('#000000', '#ffffff')).toBeCloseTo(21, 0);
    expect(contrast('#ed6c02', '#ffffff')).toBeLessThan(4.5); // the MUI default that failed the accessibility scan
  });

  it.each(['primary', 'error', 'warning', 'info', 'success'] as const)('%s text on white meets 4.5:1 (outlined chips, links, tile figures)', (name) => {
    expect(contrast(theme.palette[name].main, '#ffffff')).toBeGreaterThanOrEqual(4.5);
  });

  it.each(['primary', 'error', 'warning', 'info', 'success'] as const)('white text on a filled %s chip meets 4.5:1', (name) => {
    expect(contrast(theme.palette[name].main, theme.palette[name].contrastText)).toBeGreaterThanOrEqual(4.5);
  });
});
