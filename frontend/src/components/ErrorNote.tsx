import { Alert, Button } from '@mui/material';
import { errorText } from './errorText';

/** Error banner for failed loads/saves: announced to screen readers, optional retry. */
export default function ErrorNote({ error, onRetry }: { error: unknown; onRetry?: () => void }) {
  if (!error) return null;
  return (
    <Alert severity="error" role="alert" action={onRetry ? <Button color="inherit" size="small" sx={{ minHeight: 44 }} onClick={onRetry}>Retry</Button> : undefined}>
      {errorText(error)}
    </Alert>
  );
}
