import { useEffect, useState } from 'react';
import { AlertTriangle } from 'lucide-react';
import type { MockUsbDrive } from '../data/mockDrives';
import { haptics } from '../utils/haptics';

export type DestructiveActionType = 'format' | 'repair';

interface DestructiveDialogProps {
  action: DestructiveActionType | null;
  drive: MockUsbDrive | null;
  badSectorCount: number;
  darkMode: boolean;
  onDismiss: () => void;
  onConfirm: (action: DestructiveActionType) => void;
}

const CONFIRM_KEYWORD = 'ERASE';

export function DestructiveDialog({
  action,
  drive,
  badSectorCount,
  darkMode,
  onDismiss,
  onConfirm,
}: DestructiveDialogProps) {
  const [typedText, setTypedText] = useState('');

  useEffect(() => {
    setTypedText('');
  }, [action, drive?.id]);

  if (!action || !drive) return null;

  const isFormat = action === 'format';
  const isConfirmed = typedText === CONFIRM_KEYWORD;

  const title = isFormat ? 'DESTRUCTIVE FORMAT' : 'DESTRUCTIVE SECTOR REPAIR';
  const warningBody = isFormat
    ? 'All partitions and files on this USB drive will be permanently erased and overwritten with a new MBR + FAT32 filesystem.'
    : `Zero-filling ${badSectorCount} unreadable LBA region(s) permanently destroys data stored in those sectors to force drive firmware reallocation.`;
  const confirmLabel = isFormat ? 'Format Drive' : 'Overwrite Bad Sectors';

  return (
    <div
      className="absolute inset-0 z-50 flex items-center justify-center bg-black/70 p-4 backdrop-blur-[2px]"
      role="dialog"
      aria-modal="true"
      aria-labelledby="destructive-dialog-title"
    >
      <div
        className={`w-full rounded-[24px] border p-5 shadow-2xl ${
          darkMode
            ? 'border-[#30363D] bg-[#161B22] text-[#E6EDF3]'
            : 'border-[#CBD5E1] bg-white text-[#0F172A]'
        }`}
      >
        <div className="flex items-center gap-2.5 rounded-xl bg-[#DC2626] px-3.5 py-2.5 text-white">
          <AlertTriangle className="h-5 w-5 shrink-0" />
          <h2
            id="destructive-dialog-title"
            className="text-[14px] font-bold tracking-wide"
          >
            {title}
          </h2>
        </div>

        <div className="mt-4 space-y-3.5">
          <div
            className={`rounded-xl border border-[#DC2626] p-3 ${
              darkMode
                ? 'bg-[#450A0A] text-[#FECACA]'
                : 'bg-[#FEE2E2] text-[#7F1D1D]'
            }`}
          >
            <p className="text-[12px] font-bold leading-snug">
              TARGET: {drive.productName}
            </p>
            <p className="mt-0.5 font-mono text-[11px] tabular-nums opacity-95">
              VID: {drive.vendorIdHex}  PID: {drive.productIdHex} · {drive.capacityLabel}
            </p>
          </div>

          <p
            className={`text-[13px] leading-relaxed ${
              darkMode ? 'text-[#E6EDF3]' : 'text-[#0F172A]'
            }`}
          >
            {warningBody}
          </p>

          <div className="space-y-1.5">
            <label
              htmlFor="erase-confirm-input"
              className={`block text-[12px] font-semibold ${
                darkMode ? 'text-[#EF4444]' : 'text-[#DC2626]'
              }`}
            >
              Type ERASE in capital letters to proceed:
            </label>
            <input
              id="erase-confirm-input"
              type="text"
              autoComplete="off"
              autoCapitalize="characters"
              spellCheck={false}
              value={typedText}
              onChange={(e) => setTypedText(e.target.value)}
              placeholder="ERASE"
              className={`h-11 w-full rounded-xl border px-3.5 font-mono text-[14px] font-semibold tracking-wider outline-none transition-colors ${
                darkMode
                  ? 'border-[#EF4444]/60 bg-[#0D1117] text-[#E6EDF3] placeholder:text-[#64748B] focus:border-[#EF4444]'
                  : 'border-[#DC2626]/60 bg-[#F8FAFC] text-[#0F172A] placeholder:text-[#94A3B8] focus:border-[#DC2626]'
              }`}
            />
          </div>

          <div className="flex items-center justify-end gap-2.5 pt-1">
            <button
              type="button"
              onClick={() => {
                haptics.tap();
                onDismiss();
              }}
              className={`min-h-[44px] rounded-xl border px-4 text-[13px] font-medium whitespace-nowrap transition-colors ${
                darkMode
                  ? 'border-[#30363D] text-[#E6EDF3] hover:bg-[#21262D]'
                  : 'border-[#CBD5E1] text-[#0F172A] hover:bg-[#F1F5F9]'
              }`}
            >
              Cancel
            </button>
            <button
              type="button"
              disabled={!isConfirmed}
              onClick={() => {
                haptics.heavyTap();
                onConfirm(action);
              }}
              className={`min-h-[44px] rounded-xl px-4 text-[13px] font-bold whitespace-nowrap transition-colors ${
                isConfirmed
                  ? 'bg-[#DC2626] text-white hover:bg-[#B91C1C] active:scale-[0.98]'
                  : 'cursor-not-allowed bg-[#DC2626]/25 text-white/45'
              }`}
            >
              {confirmLabel}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
