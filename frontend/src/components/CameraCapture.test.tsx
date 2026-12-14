import { useState } from 'react';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import CameraCapture, { CAMERA_MESSAGES, classifyCameraError } from './CameraCapture';
import { fitWithin } from '../imageUtils';

describe('fitWithin (photo downscale arithmetic)', () => {
  it('shrinks the long side to 1024 and keeps the aspect ratio', () => {
    expect(fitWithin(4000, 3000)).toEqual({ width: 1024, height: 768 });
    expect(fitWithin(3000, 4000)).toEqual({ width: 768, height: 1024 });
    expect(fitWithin(1920, 1080)).toEqual({ width: 1024, height: 576 });
  });
  it('never enlarges a small image', () => {
    expect(fitWithin(640, 480)).toEqual({ width: 640, height: 480 });
    expect(fitWithin(1024, 1024)).toEqual({ width: 1024, height: 1024 });
  });
  it('honours another limit, never returns 0 px and copes with junk', () => {
    expect(fitWithin(2000, 1000, 500)).toEqual({ width: 500, height: 250 });
    expect(fitWithin(10000, 1)).toEqual({ width: 1024, height: 1 });
    expect(fitWithin(0, 100)).toEqual({ width: 0, height: 0 });
  });
});

describe('classifyCameraError', () => {
  it.each([['NotAllowedError', 'denied'], ['SecurityError', 'denied'], ['NotFoundError', 'notfound'], ['OverconstrainedError', 'notfound'], ['AbortError', 'other']])(
    '%s -> %s', (name, expected) => expect(classifyCameraError({ name })).toBe(expected));
});

const drawImage = vi.fn();
const stopTrack = vi.fn();
const stream = { getTracks: () => [{ stop: stopTrack }] } as unknown as MediaStream;

function setMediaDevices(value: unknown) {
  Object.defineProperty(navigator, 'mediaDevices', { configurable: true, value });
}

beforeEach(() => {
  drawImage.mockClear();
  stopTrack.mockClear();
  HTMLCanvasElement.prototype.getContext = vi.fn(() => ({ drawImage })) as never;
  HTMLCanvasElement.prototype.toBlob = function (cb: BlobCallback, type?: string) { cb(new Blob(['jpeg-bytes'], { type })); };
  URL.createObjectURL = vi.fn(() => 'blob:preview');
  URL.revokeObjectURL = vi.fn();
  Object.defineProperty(HTMLVideoElement.prototype, 'videoWidth', { configurable: true, get: () => 1920 });
  Object.defineProperty(HTMLVideoElement.prototype, 'videoHeight', { configurable: true, get: () => 1080 });
});
afterEach(() => { setMediaDevices(undefined); Reflect.deleteProperty(globalThis, 'createImageBitmap'); });

function Harness({ onPhoto }: { onPhoto?: (b: Blob | null) => void }) {
  const [photo, setPhoto] = useState<Blob | null>(null);
  return <CameraCapture value={photo} onChange={(p) => { setPhoto(p); onPhoto?.(p); }} />;
}

describe('<CameraCapture>', () => {
  it('takes a photo drawn at max 1024 px as JPEG, stops the camera, and Retake restarts it', async () => {
    const getUserMedia = vi.fn().mockResolvedValue(stream);
    setMediaDevices({ getUserMedia });
    const onPhoto = vi.fn();
    render(<Harness onPhoto={onPhoto} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Take photo' }));

    expect(getUserMedia.mock.calls[0][0]).toMatchObject({ video: { facingMode: { ideal: 'environment' } }, audio: false }); // rear camera preferred
    expect(drawImage).toHaveBeenCalledWith(expect.anything(), 0, 0, 1024, 576);
    const blob = onPhoto.mock.calls[0][0] as Blob;
    expect(blob.type).toBe('image/jpeg');
    expect(await screen.findByAltText('Captured candidate photo')).toBeInTheDocument();
    expect(stopTrack).toHaveBeenCalled(); // tracks stopped after capture

    await userEvent.click(screen.getByRole('button', { name: 'Retake' }));
    expect(onPhoto).toHaveBeenLastCalledWith(null);
    expect(await screen.findByRole('button', { name: 'Take photo' })).toBeInTheDocument();
    expect(getUserMedia).toHaveBeenCalledTimes(2);
  });

  it('toggles between rear and front camera', async () => {
    const getUserMedia = vi.fn().mockResolvedValue(stream);
    setMediaDevices({ getUserMedia });
    render(<Harness />);
    await userEvent.click(await screen.findByRole('button', { name: 'Switch camera' }));
    await waitFor(() => expect(getUserMedia).toHaveBeenCalledTimes(2));
    expect(getUserMedia.mock.calls[1][0].video.facingMode).toEqual({ ideal: 'user' });
  });

  it('stops the camera when it unmounts', async () => {
    setMediaDevices({ getUserMedia: vi.fn().mockResolvedValue(stream) });
    const { unmount } = render(<Harness />);
    await screen.findByRole('button', { name: 'Take photo' });
    unmount();
    expect(stopTrack).toHaveBeenCalled();
  });

  it('permission denied: clear message and the file fallback still works (downscaled through the canvas)', async () => {
    setMediaDevices({ getUserMedia: vi.fn().mockRejectedValue(Object.assign(new Error('x'), { name: 'NotAllowedError' })) });
    globalThis.createImageBitmap = vi.fn(async () => ({ width: 4000, height: 3000, close: vi.fn() })) as never;
    const onPhoto = vi.fn();
    render(<Harness onPhoto={onPhoto} />);
    expect(await screen.findByText(CAMERA_MESSAGES.denied)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Take photo' })).toBeNull();

    await userEvent.upload(screen.getByLabelText('Choose a file'), new File(['x'], 'big.png', { type: 'image/png' }));
    await waitFor(() => expect(onPhoto).toHaveBeenCalled());
    expect(drawImage).toHaveBeenCalledWith(expect.anything(), 0, 0, 1024, 768);
    expect((onPhoto.mock.calls[0][0] as Blob).type).toBe('image/jpeg');
  });

  it('no camera on the device: says so', async () => {
    setMediaDevices({ getUserMedia: vi.fn().mockRejectedValue(Object.assign(new Error('x'), { name: 'NotFoundError' })) });
    render(<Harness />);
    expect(await screen.findByText(CAMERA_MESSAGES.notfound)).toBeInTheDocument();
  });

  it('insecure origin (no mediaDevices): tells the guard to open the secure address', async () => {
    setMediaDevices(undefined);
    Object.defineProperty(window, 'isSecureContext', { configurable: true, value: false });
    render(<Harness />);
    expect(await screen.findByText(/Open via the secure address/)).toBeInTheDocument();
    expect(screen.getByLabelText('Use phone camera app')).toHaveAttribute('capture', 'environment');
    Reflect.deleteProperty(window, 'isSecureContext');
  });

  it('a file that is not an image is rejected with a message', async () => {
    setMediaDevices(undefined);
    globalThis.createImageBitmap = vi.fn().mockRejectedValue(new Error('bad')) as never;
    render(<Harness />);
    await userEvent.upload(screen.getByLabelText('Choose a file'), new File(['x'], 'a.png', { type: 'image/png' }));
    expect(await screen.findByText(/could not be read as an image/)).toBeInTheDocument();
  });
});
