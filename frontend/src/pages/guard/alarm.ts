// Terminated alarm: WebAudio beeps (no binary assets) + vibration. Browsers block audio until a user gesture,
// so the guard turns it on explicitly ("Enable sound"); that tap creates/resumes the AudioContext.

type Ctx = AudioContext;

export interface Alarm {
  /** Must be called from a click/tap. Resolves false when WebAudio is unavailable. */
  enable: () => Promise<boolean>;
  disable: () => void;
  isEnabled: () => boolean;
  /** Three loud beeps + vibration pattern (vibration works even with sound off). */
  ring: () => void;
}

export function createAlarm(): Alarm {
  let ctx: Ctx | null = null;
  let enabled = false;

  const beeps = (count = 3) => {
    if (!ctx) return;
    const start = ctx.currentTime;
    for (let i = 0; i < count; i++) {
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = 'square';
      osc.frequency.value = i % 2 === 0 ? 880 : 660;
      const t = start + i * 0.35;
      gain.gain.setValueAtTime(0.0001, t);
      gain.gain.exponentialRampToValueAtTime(0.25, t + 0.02);
      gain.gain.exponentialRampToValueAtTime(0.0001, t + 0.28);
      osc.connect(gain).connect(ctx.destination);
      osc.start(t);
      osc.stop(t + 0.3);
    }
  };

  return {
    async enable() {
      const Ctor: typeof AudioContext | undefined = globalThis.AudioContext ?? (globalThis as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
      if (!Ctor) return false;
      try {
        ctx = ctx ?? new Ctor();
        await ctx.resume();
        enabled = true;
        beeps(1); // short confirmation so the guard hears that it works
        return true;
      } catch { return false; }
    },
    disable() { enabled = false; },
    isEnabled: () => enabled,
    ring() {
      if (enabled) { try { beeps(); } catch { /* audio is best effort */ } }
      try { navigator.vibrate?.([300, 150, 300, 150, 600]); } catch { /* not supported */ }
    },
  };
}
