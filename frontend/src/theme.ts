import { createTheme } from '@mui/material';

/**
 * Brand blue plus warning/info shades dark enough for text on white (WCAG 2.1 AA needs 4.5:1; MUI's defaults for
 * warning #ed6c02 and info #0288d1 only reach about 3.1:1 and 3.9:1, which fails for the small outlined chips).
 * theme.test.ts keeps every palette colour that is used as text above the limit.
 */
export const theme = createTheme({
  palette: {
    primary: { main: '#1a56a0' },
    warning: { main: '#b45309' },
    info: { main: '#01579b' },
  },
});
