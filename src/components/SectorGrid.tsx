import { memo, useCallback, useState } from 'react';
import type { SectorState } from '../data/mockDrives';
import { haptics } from '../utils/haptics';

interface SectorGridProps {
  sectors: SectorState[];
  totalBlocks: number;
  darkMode: boolean;
}

function getCellColor(state: SectorState, darkMode: boolean): string {
  switch (state) {
    case 'ok':
      return darkMode ? 'bg-[#10B981]' : 'bg-[#059669]';
    case 'slow':
      return 'bg-[#F59E0B]';
    case 'bad':
      return 'bg-[#EF4444]';
    case 'unscanned':
    default:
      return darkMode ? 'bg-[#1E2638]' : 'bg-[#E2E8F0]';
  }
}

function getStateLabel(state: SectorState): string {
  switch (state) {
    case 'ok':
      return 'Healthy';
    case 'slow':
      return 'Slow Read (>150ms)';
    case 'bad':
      return 'Unreadable (Bad LBA)';
    case 'unscanned':
    default:
      return 'Unscanned';
  }
}

function getDiagnosticStatus(state: SectorState): string {
  switch (state) {
    case 'bad':
      return 'Bad Block - Read Error';
    case 'slow':
      return 'Slow Block - High Latency';
    case 'ok':
      return 'Healthy Block - Verified';
    case 'unscanned':
    default:
      return 'Unscanned Block';
  }
}

function getStatusAccentClass(state: SectorState, darkMode: boolean): string {
  switch (state) {
    case 'bad':
      return 'text-[#EF4444]';
    case 'slow':
      return darkMode ? 'text-[#FBBF24]' : 'text-[#D97706]';
    case 'ok':
      return darkMode ? 'text-[#34D399]' : 'text-[#059669]';
    case 'unscanned':
    default:
      return darkMode ? 'text-[#94A3B8]' : 'text-[#64748B]';
  }
}

function getStatusDotClass(state: SectorState, darkMode: boolean): string {
  switch (state) {
    case 'bad':
      return 'bg-[#EF4444]';
    case 'slow':
      return 'bg-[#F59E0B]';
    case 'ok':
      return darkMode ? 'bg-[#10B981]' : 'bg-[#059669]';
    case 'unscanned':
    default:
      return darkMode ? 'bg-[#64748B]' : 'bg-[#94A3B8]';
  }
}

interface SectorCellProps {
  index: number;
  state: SectorState;
  isSelected: boolean;
  darkMode: boolean;
  onToggle: (index: number, state: SectorState) => void;
  onHover: (index: number) => void;
  onFocusCell: (index: number) => void;
  onBlurCell: () => void;
}

const SectorCell = memo(function SectorCell({
  index,
  state,
  isSelected,
  darkMode,
  onToggle,
  onHover,
  onFocusCell,
  onBlurCell,
}: SectorCellProps) {
  return (
    <button
      type="button"
      onClick={() => onToggle(index, state)}
      onPointerEnter={(e) => {
        if (e.pointerType !== 'touch') {
          onHover(index);
        }
      }}
      onPointerDown={(e) => {
        if (e.pointerType === 'touch') {
          onHover(index);
        }
      }}
      onFocus={() => onFocusCell(index)}
      onBlur={onBlurCell}
      aria-label={`Block cluster ${index + 1}: ${getDiagnosticStatus(state)}`}
      className={`h-[11px] w-full rounded-[3px] transition-transform duration-100 hover:z-10 hover:scale-125 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${getCellColor(
        state,
        darkMode,
      )} ${
        isSelected
          ? `scale-125 z-10 ring-2 ${darkMode ? 'ring-white' : 'ring-[#0F172A]'}`
          : ''
      }`}
    />
  );
});

export const SectorGrid = memo(function SectorGrid({
  sectors,
  totalBlocks,
  darkMode,
}: SectorGridProps) {
  const [selectedIndex, setSelectedIndex] = useState<number | null>(null);
  const [hoveredIndex, setHoveredIndex] = useState<number | null>(null);
  const blockChunkSize = Math.max(1, Math.floor(totalBlocks / Math.max(1, sectors.length)));

  const handleToggle = useCallback((idx: number, state: SectorState) => {
    if (state === 'bad') {
      haptics.badSector();
    } else {
      haptics.tap();
    }
    setSelectedIndex((prev) => {
      const next = prev === idx ? null : idx;
      if (next === null) {
        setHoveredIndex(null);
      }
      return next;
    });
  }, []);

  const handleHover = useCallback((idx: number) => {
    setHoveredIndex(idx);
  }, []);

  const handleGridMouseLeave = useCallback(() => {
    setHoveredIndex(null);
  }, []);

  const handleFocusCell = useCallback((idx: number) => {
    setHoveredIndex(idx);
  }, []);

  const handleBlurCell = useCallback(() => {
    setHoveredIndex(null);
  }, []);

  const activeIndex = hoveredIndex ?? selectedIndex;
  const activeState = activeIndex !== null ? sectors[activeIndex] : null;
  const activeStartLba = activeIndex !== null ? activeIndex * blockChunkSize : 0;

  const selectedState = selectedIndex !== null ? sectors[selectedIndex] : null;
  const selectedStartLba = selectedIndex !== null ? selectedIndex * blockChunkSize : 0;
  const selectedEndLba =
    selectedIndex !== null ? Math.min(totalBlocks - 1, (selectedIndex + 1) * blockChunkSize - 1) : 0;

  const mutedText = darkMode ? 'text-[#94A3B8]' : 'text-[#64748B]';

  // Position tooltip above the active row with edge-clamped horizontal alignment
  const totalCols = 20;
  const totalRows = Math.max(1, Math.ceil(sectors.length / totalCols));
  const activeCol = activeIndex !== null ? activeIndex % totalCols : 0;
  const activeRow = activeIndex !== null ? Math.floor(activeIndex / totalCols) : 0;
  const bottomPercent = ((totalRows - activeRow) / totalRows) * 100;

  const horizontalStyle =
    activeCol <= 4
      ? { left: '0px' }
      : activeCol >= 15
        ? { right: '0px' }
        : { left: `${((activeCol + 0.5) / totalCols) * 100}%`, transform: 'translateX(-50%)' };

  return (
    <div className="space-y-2.5">
      <div className="flex items-center justify-between gap-2">
        <span className="text-[13px] font-semibold">Sector Map</span>
        <span className={`font-mono text-[11px] tabular-nums ${mutedText}`}>
          {sectors.length} clusters · {(totalBlocks / 1_000_000).toFixed(1)}M LBAs
        </span>
      </div>

      <div
        className={`rounded-xl border p-2.5 ${
          darkMode ? 'border-[#242D3F] bg-[#0E131D]' : 'border-[#E2E8F0] bg-[#F8FAFC]'
        }`}
        style={{ contain: 'style' }}
      >
        <div
          className="relative"
          onMouseLeave={handleGridMouseLeave}
        >
          {activeIndex !== null && activeState && (
            <div
              role="tooltip"
              style={{
                bottom: `calc(${bottomPercent}% + 6px)`,
                ...horizontalStyle,
              }}
              className={`pointer-events-none absolute z-30 flex max-w-full items-center gap-1.5 whitespace-nowrap rounded-lg border px-2.5 py-1.5 font-mono text-[10px] tabular-nums shadow-lg ${
                darkMode
                  ? 'border-[#334155] bg-[#090D14] text-[#F8FAFC]'
                  : 'border-[#CBD5E1] bg-[#0F172A] text-white'
              }`}
            >
              <span
                className={`h-2 w-2 shrink-0 rounded-[2px] ${getStatusDotClass(
                  activeState,
                  darkMode,
                )}`}
                aria-hidden="true"
              />
              <span className="truncate">
                LBA {activeStartLba.toLocaleString()}:{' '}
                <span className={`font-semibold ${getStatusAccentClass(activeState, true)}`}>
                  {getDiagnosticStatus(activeState)}
                </span>
              </span>
            </div>
          )}

          <div
            className="grid grid-cols-[repeat(20,minmax(0,1fr))] gap-[3px]"
            role="grid"
            aria-label="Disk surface sector map"
          >
            {sectors.map((state, idx) => (
              <SectorCell
                key={idx}
                index={idx}
                state={state}
                isSelected={selectedIndex === idx}
                darkMode={darkMode}
                onToggle={handleToggle}
                onHover={handleHover}
                onFocusCell={handleFocusCell}
                onBlurCell={handleBlurCell}
              />
            ))}
          </div>
        </div>
      </div>

      <div className={`flex items-center justify-between text-[11px] ${mutedText}`}>
        <div className="flex items-center gap-3.5">
          <span className="inline-flex items-center gap-1.5">
            <span
              className={`inline-block h-2 w-2 rounded-[2px] ${
                darkMode ? 'bg-[#10B981]' : 'bg-[#059669]'
              }`}
            />
            OK
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="inline-block h-2 w-2 rounded-[2px] bg-[#F59E0B]" />
            Slow
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="inline-block h-2 w-2 rounded-[2px] bg-[#EF4444]" />
            Bad
          </span>
        </div>
        <span className="text-[11px]">Hover or tap block</span>
      </div>

      {selectedIndex !== null && selectedState && (
        <div
          className={`flex items-center justify-between gap-2 rounded-xl border px-3 py-2 font-mono text-[10.5px] tabular-nums ${
            darkMode
              ? 'border-[#242D3F] bg-[#0E131D] text-[#F8FAFC]'
              : 'border-[#DDE3EE] bg-[#F8FAFC] text-[#0F172A]'
          }`}
        >
          <span className="truncate">
            LBA {selectedStartLba.toLocaleString()}..{selectedEndLba.toLocaleString()}
          </span>
          <span
            className={`shrink-0 whitespace-nowrap ${
              selectedState === 'bad'
                ? 'font-semibold text-[#EF4444]'
                : selectedState === 'slow'
                  ? 'font-semibold text-[#D97706]'
                  : selectedState === 'ok'
                    ? darkMode
                      ? 'font-semibold text-[#34D399]'
                      : 'font-semibold text-[#059669]'
                    : 'opacity-70'
            }`}
          >
            {selectedState === 'bad' ? 'Bad LBA' : getStateLabel(selectedState)}
          </span>
        </div>
      )}
    </div>
  );
});
