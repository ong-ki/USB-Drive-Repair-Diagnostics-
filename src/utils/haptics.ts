export const HAPTIC_PATTERNS = {
  tap: 12,
  heavyTap: [18, 25, 18] as number[],
  badSector: [45, 35, 85] as number[],
  complete: [15, 40, 25] as number[],
};

let hapticsEnabled = true;

export function setHapticsEnabled(enabled: boolean): void {
  hapticsEnabled = enabled;
  if (!enabled && typeof navigator !== 'undefined' && typeof navigator.vibrate === 'function') {
    try {
      navigator.vibrate(0);
    } catch {
      // Ignore browser restrictions
    }
  }
}

export function isHapticsEnabled(): boolean {
  return hapticsEnabled;
}

function trigger(pattern: number | number[]): boolean {
  if (!hapticsEnabled) return false;
  if (typeof navigator === 'undefined' || typeof navigator.vibrate !== 'function') {
    return false;
  }
  try {
    return navigator.vibrate(pattern);
  } catch {
    return false;
  }
}

export const haptics = {
  tap: () => trigger(HAPTIC_PATTERNS.tap),
  heavyTap: () => trigger(HAPTIC_PATTERNS.heavyTap),
  badSector: () => trigger(HAPTIC_PATTERNS.badSector),
  complete: () => trigger(HAPTIC_PATTERNS.complete),
};
