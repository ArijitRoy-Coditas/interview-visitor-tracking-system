import { useEffect, useRef, useState } from 'react';
import { Alert, Box, Button, Stack, Typography } from '@mui/material';
import CameraAltIcon from '@mui/icons-material/CameraAlt';
import FlipCameraAndroidIcon from '@mui/icons-material/FlipCameraAndroid';
import ReplayIcon from '@mui/icons-material/Replay';
import PhotoLibraryIcon from '@mui/icons-material/PhotoLibrary';
import { drawToJpeg, fileToJpeg } from '../imageUtils';

export type CameraProblem = 'insecure' | 'unsupported' | 'denied' | 'notfound' | 'other';

export const CAMERA_MESSAGES: Record<CameraProblem, string> = {
  insecure: 'The camera only works on a secure connection. Open via the secure address (https), or choose a photo file below.',
  unsupported: 'This browser cannot use the camera. Choose a photo file below.',
  denied: 'Camera permission was denied. Allow camera access in the browser settings and try again, or choose a photo file below.',
  notfound: 'No camera was found on this device. Choose a photo file below.',
  other: 'The camera could not be started. Try again, or choose a photo file below.',
};

/** Pure mapping of a getUserMedia failure (or missing API) to a guard-friendly category. */
export function classifyCameraError(err: unknown): CameraProblem {
  const name = (err as { name?: string } | null)?.name ?? '';
  if (name === 'NotAllowedError' || name === 'PermissionDeniedError' || name === 'SecurityError') return 'denied';
  if (name === 'NotFoundError' || name === 'DevicesNotFoundError' || name === 'OverconstrainedError') return 'notfound';
  return 'other';
}

function missingApiProblem(): CameraProblem | null {
  if (typeof navigator !== 'undefined' && typeof navigator.mediaDevices?.getUserMedia === 'function') return null;
  return typeof window !== 'undefined' && window.isSecureContext === false ? 'insecure' : 'unsupported';
}

interface Props {
  /** The captured photo (already downscaled JPEG) or null. Controlled by the parent so it survives re-renders and retries. */
  value: Blob | null;
  onChange: (photo: Blob | null) => void;
  /** Error to show under the camera (e.g. the server rejected the photo). */
  error?: string | null;
}

/**
 * Live camera preview -> "Take photo" (canvas, max 1024 px, JPEG ~0.8) -> preview with "Retake".
 * Falls back to a file input when the camera is missing, denied or the page is not on HTTPS.
 * All camera tracks are stopped after capture and on unmount.
 */
export default function CameraCapture({ value, onChange, error }: Props) {
  const [facing, setFacing] = useState<'environment' | 'user'>('environment'); // rear camera preferred (phones)
  const [stream, setStream] = useState<MediaStream | null>(null);
  const [problem, setProblem] = useState<CameraProblem | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [localError, setLocalError] = useState<string | null>(null);
  const [previewUrl, setPreviewUrl] = useState<string | null>(null);
  const videoRef = useRef<HTMLVideoElement | null>(null);

  // camera on while there is no photo; off (tracks stopped) as soon as there is one, and on unmount
  useEffect(() => {
    if (value) return;
    const missing = missingApiProblem();
    if (missing) { setProblem(missing); return; }
    let cancelled = false;
    let current: MediaStream | null = null;
    setProblem(null);
    navigator.mediaDevices
      .getUserMedia({ video: { facingMode: { ideal: facing } }, audio: false })
      .then((s) => {
        if (cancelled) { s.getTracks().forEach((t) => t.stop()); return; }
        current = s;
        setStream(s);
      })
      .catch((e) => { if (!cancelled) setProblem(classifyCameraError(e)); });
    return () => {
      cancelled = true;
      current?.getTracks().forEach((t) => t.stop());
      setStream(null);
    };
  }, [value, facing, attempt]);

  useEffect(() => {
    if (!value) { setPreviewUrl(null); return; }
    const url = URL.createObjectURL(value);
    setPreviewUrl(url);
    return () => URL.revokeObjectURL(url);
  }, [value]);

  async function takePhoto() {
    const video = videoRef.current;
    setLocalError(null);
    if (!video || !video.videoWidth || !video.videoHeight) { setLocalError('The camera is not ready yet. Wait a second and try again.'); return; }
    try { onChange(await drawToJpeg(video, video.videoWidth, video.videoHeight)); }
    catch (e) { setLocalError((e as Error).message); }
  }

  async function onFile(e: React.ChangeEvent<HTMLInputElement>) {
    const file = e.target.files?.[0];
    e.target.value = ''; // allow choosing the same file again
    if (!file) return;
    setLocalError(null);
    try { onChange(await fileToJpeg(file)); }
    catch { setLocalError('That file could not be read as an image. Please choose a photo.'); }
  }

  const shownError = error ?? localError;

  return (
    <Stack spacing={1.5}>
      <Typography variant="subtitle1" component="h2">Candidate photo <span aria-hidden="true">*</span></Typography>

      {problem && !value && (
        <Alert severity="warning" role="alert" action={problem === 'denied' || problem === 'other' ?
          <Button color="inherit" size="small" onClick={() => setAttempt((n) => n + 1)}>Try camera again</Button> : undefined}>
          {CAMERA_MESSAGES[problem]}
        </Alert>
      )}

      {value && previewUrl ? (
        <Box component="img" src={previewUrl} alt="Captured candidate photo" sx={{ width: '100%', maxHeight: 360, objectFit: 'contain', bgcolor: 'grey.900', borderRadius: 1 }} />
      ) : stream ? (
        <Box component="video" autoPlay playsInline muted aria-label="Live camera preview"
          ref={(el: HTMLVideoElement | null) => { videoRef.current = el; if (el && el.srcObject !== stream) el.srcObject = stream; }}
          sx={{ width: '100%', maxHeight: 360, bgcolor: 'grey.900', borderRadius: 1, objectFit: 'contain' }} />
      ) : !problem ? (
        <Typography color="text.secondary" role="status">Starting camera…</Typography>
      ) : null}

      {shownError && <Alert severity="error" role="alert">{shownError}</Alert>}

      <Stack direction="row" spacing={1} flexWrap="wrap" useFlexGap>
        {value ? (
          <Button variant="outlined" startIcon={<ReplayIcon />} onClick={() => { setLocalError(null); onChange(null); }} sx={{ minHeight: 48 }}>Retake</Button>
        ) : (
          <>
            {stream && <Button variant="contained" startIcon={<CameraAltIcon />} onClick={takePhoto} sx={{ minHeight: 48 }}>Take photo</Button>}
            {stream && <Button variant="outlined" startIcon={<FlipCameraAndroidIcon />} onClick={() => setFacing((f) => (f === 'environment' ? 'user' : 'environment'))} sx={{ minHeight: 48 }}>Switch camera</Button>}
          </>
        )}
        {!value && (
          <>
            <Button component="label" variant="outlined" startIcon={<CameraAltIcon />} sx={{ minHeight: 48 }}>
              Use phone camera app
              <input hidden type="file" accept="image/*" capture="environment" aria-label="Use phone camera app" onChange={onFile} />
            </Button>
            <Button component="label" variant="outlined" startIcon={<PhotoLibraryIcon />} sx={{ minHeight: 48 }}>
              Choose a file
              <input hidden type="file" accept="image/*" aria-label="Choose a file" onChange={onFile} />
            </Button>
          </>
        )}
      </Stack>
    </Stack>
  );
}
