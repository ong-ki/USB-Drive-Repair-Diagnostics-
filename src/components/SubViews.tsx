import { Suspense, lazy, useState } from 'react';
import { BarChart3 } from 'lucide-react';
import {
  type MockUsbDrive,
  type ScsiLogEntry,
  runSimulatedScsiCommand,
} from '../data/mockDrives';
import type { SmartMetricKey } from './SmartHistoryChart';
import { haptics } from '../utils/haptics';

const SmartHistoryChart = lazy(() =>
  import('./SmartHistoryChart').then((m) => ({ default: m.SmartHistoryChart })),
);
const FlashReadSpeedChart = lazy(() =>
  import('./SmartHistoryChart').then((m) => ({ default: m.FlashReadSpeedChart })),
);

interface SubViewBaseProps {
  drive: MockUsbDrive;
  darkMode: boolean;
}

interface HealthCheckViewProps extends SubViewBaseProps {
  onSwitchToSmartDrive?: () => void;
}

export function UsbInfoView({ drive, darkMode }: SubViewBaseProps) {
  const cardCls = darkMode
    ? 'border-[#242D3F] bg-[#131822] text-[#F8FAFC]'
    : 'border-[#DDE3EE] bg-white text-[#0F172A] shadow-[0_2px_10px_-4px_rgba(15,23,42,0.06)]';
  const mutedCls = darkMode ? 'text-[#94A3B8]' : 'text-[#64748B]';
  const dividerCls = darkMode ? 'border-[#242D3F]' : 'border-[#E2E8F0]';

  const rows: [string, string][] = [
    ['VID / PID', `${drive.vendorIdHex} / ${drive.productIdHex}`],
    ['Manufacturer', drive.manufacturer],
    ['Product', drive.productName],
    ['Serial Number', drive.serial],
    ['Device Path', drive.devicePath],
    ['Bulk MaxPacket', `IN ${drive.maxPacketIn}B · OUT ${drive.maxPacketOut}B`],
    ['Block Size', `${drive.blockSize} bytes`],
    ['Total Blocks', drive.totalBlocks.toLocaleString()],
    ['Total Capacity', drive.capacityLabel],
  ];

  return (
    <div className="space-y-3.5">
      {/* Compact Drive Context Strip */}
      <div
        className={`flex items-center justify-between gap-3 rounded-2xl border px-4 py-3 ${
          darkMode
            ? 'border-[#242D3F] bg-[#161E2E] text-[#F8FAFC]'
            : 'border-[#DDE3EE] bg-[#F8FAFC] text-[#0F172A]'
        }`}
      >
        <div className="min-w-0">
          <p className="truncate text-[13px] font-semibold">{drive.productName}</p>
          <p className={`mt-0.5 font-mono text-[11px] tabular-nums ${mutedCls}`}>
            {drive.partitionScheme} · {drive.blockSize}B logical blocks
          </p>
        </div>
        <span
          className={`shrink-0 font-mono text-[13px] font-bold tabular-nums ${
            darkMode ? 'text-[#60A5FA]' : 'text-[#2563EB]'
          }`}
        >
          {drive.capacityLabel}
        </span>
      </div>

      {/* Hardware & Capacity Descriptors */}
      <div className={`rounded-2xl border p-4 ${cardCls}`}>
        <h3 className="mb-2.5 text-[14px] font-semibold">Hardware &amp; Bus Descriptors</h3>
        <div>
          {rows.map(([label, value], idx) => (
            <div
              key={label}
              className={`flex items-baseline justify-between gap-3 py-2 text-[12px] ${
                idx > 0 ? `border-t ${dividerCls}` : ''
              }`}
            >
              <span className={`shrink-0 ${mutedCls}`}>{label}</span>
              <span className="truncate font-mono text-right tabular-nums">{value}</span>
            </div>
          ))}
        </div>
      </div>

      {/* Partition Table */}
      <div className={`rounded-2xl border p-4 ${cardCls}`}>
        <div className="mb-3 flex items-baseline justify-between gap-2">
          <h3 className="text-[14px] font-semibold">
            Partition Table · {drive.partitionScheme}
          </h3>
          <span className={`font-mono text-[11px] tabular-nums ${mutedCls}`}>
            {drive.partitions.length} {drive.partitions.length === 1 ? 'entry' : 'entries'}
          </span>
        </div>

        {drive.diskGuid && (
          <div
            className={`mb-3 rounded-xl border px-3 py-2 text-[11px] ${
              darkMode
                ? 'border-[#242D3F] bg-[#0E131D]'
                : 'border-[#E2E8F0] bg-[#F8FAFC]'
            }`}
          >
            <span className={mutedCls}>Disk GUID</span>
            <span className="mt-0.5 block truncate font-mono tabular-nums">{drive.diskGuid}</span>
          </div>
        )}

        <div className="space-y-3">
          {drive.partitions.map((part, i) => (
            <div key={part.index} className={i > 0 ? `border-t pt-3 ${dividerCls}` : ''}>
              <div className="flex items-baseline justify-between gap-2">
                <span className="truncate text-[13px] font-semibold">
                  #{part.index} {part.name}
                </span>
                <span className="shrink-0 font-mono text-[12px] font-semibold tabular-nums">
                  {part.sizeLabel}
                </span>
              </div>
              <p className={`mt-0.5 text-[11px] ${mutedCls}`}>{part.typeLabel}</p>
              <p className={`mt-0.5 font-mono text-[11px] tabular-nums ${mutedCls}`}>
                LBA {part.startLba.toLocaleString()} ..{' '}
                {(part.startLba + part.sectorCount - 1).toLocaleString()}
              </p>
            </div>
          ))}
        </div>
      </div>
    </div>
  );
}

export function ScsiConsoleView({ drive, darkMode }: SubViewBaseProps) {
  const [logs, setLogs] = useState<ScsiLogEntry[]>(() => [
    runSimulatedScsiCommand('INQUIRY', drive, 1),
    runSimulatedScsiCommand('READ_CAP', drive, 2),
  ]);

  const sendCommand = (cmd: 'INQUIRY' | 'TUR' | 'READ_CAP' | 'REQ_SENSE') => {
    haptics.tap();
    setLogs((prev) => [
      runSimulatedScsiCommand(cmd, drive, prev.length + 1),
      ...prev.slice(0, 9),
    ]);
  };

  const cardCls = darkMode
    ? 'border-[#242D3F] bg-[#131822] text-[#F8FAFC]'
    : 'border-[#DDE3EE] bg-white text-[#0F172A] shadow-[0_2px_10px_-4px_rgba(15,23,42,0.06)]';
  const mutedCls = darkMode ? 'text-[#94A3B8]' : 'text-[#64748B]';
  const btnCls = darkMode
    ? 'border-[#242D3F] bg-[#0E131D] text-[#F8FAFC] hover:border-[#60A5FA]/60 hover:bg-[#161E2E]'
    : 'border-[#DDE3EE] bg-[#F8FAFC] text-[#0F172A] hover:border-[#2563EB]/60 hover:bg-[#EFF6FF]';

  return (
    <div className="space-y-3.5">
      <div className={`rounded-2xl border p-4 ${cardCls}`}>
        <div className="mb-3 flex items-baseline justify-between gap-2">
          <h3 className="text-[13px] font-semibold">Bulk-Only SCSI CDB</h3>
          <span className={`font-mono text-[10px] ${mutedCls}`}>USB BOT</span>
        </div>
        <div className="grid grid-cols-2 gap-2">
          {(
            [
              ['INQUIRY', 'INQUIRY', '0x12'],
              ['TUR', 'TEST UNIT READY', '0x00'],
              ['READ_CAP', 'READ CAPACITY', '0x25'],
              ['REQ_SENSE', 'REQUEST SENSE', '0x03'],
            ] as const
          ).map(([key, label, opcode]) => (
            <button
              key={key}
              type="button"
              onClick={() => sendCommand(key)}
              className={`flex min-h-[46px] flex-col items-start justify-center rounded-xl border px-3 py-2 text-left transition-colors active:scale-[0.98] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${btnCls}`}
            >
              <span className="font-mono text-[11px] font-semibold leading-tight">{label}</span>
              <span className={`mt-0.5 font-mono text-[10px] ${mutedCls}`}>CDB {opcode}</span>
            </button>
          ))}
        </div>
      </div>

      <div className="space-y-2.5">
        {logs.map((entry) => (
          <div key={entry.id} className={`rounded-2xl border p-4 ${cardCls}`}>
            <div className="flex items-center justify-between gap-2">
              <span className="truncate font-mono text-[12px] font-semibold">{entry.command}</span>
              <span
                className={`shrink-0 font-mono text-[11px] font-semibold tabular-nums ${
                  darkMode ? 'text-[#34D399]' : 'text-[#059669]'
                }`}
              >
                {entry.cswStatus}
              </span>
            </div>
            <p className={`mt-1 font-mono text-[11px] tabular-nums ${mutedCls}`}>
              CDB: {entry.cdbHex} · {entry.timestamp}
            </p>
            <div
              className={`mt-2.5 rounded-xl border px-3 py-2.5 font-mono text-[10px] leading-relaxed tabular-nums ${
                darkMode
                  ? 'border-[#242D3F] bg-[#0B0E14] text-[#93C5FD]'
                  : 'border-[#E2E8F0] bg-[#0F172A] text-[#E2E8F0]'
              }`}
            >
              {entry.rawHex}
            </div>
            <p className={`mt-2 text-[11px] leading-snug ${mutedCls}`}>{entry.parsed}</p>
          </div>
        ))}
      </div>
    </div>
  );
}

const ATTR_ID_TO_METRIC: Record<string, SmartMetricKey> = {
  '0x05': 'reallocated',
  '0xC5': 'pending',
  '0xC2': 'temperature',
  '0xE7': 'wearPercent',
};

export function HealthCheckView({
  drive,
  darkMode,
  onSwitchToSmartDrive,
}: HealthCheckViewProps) {
  const [selectedMetric, setSelectedMetric] = useState<SmartMetricKey>('reallocated');
  const [benchRunCount, setBenchRunCount] = useState(1);

  const cardCls = darkMode
    ? 'border-[#242D3F] bg-[#131822] text-[#F8FAFC]'
    : 'border-[#DDE3EE] bg-white text-[#0F172A] shadow-[0_2px_10px_-4px_rgba(15,23,42,0.06)]';
  const mutedCls = darkMode ? 'text-[#94A3B8]' : 'text-[#64748B]';
  const dividerCls = darkMode ? 'border-[#242D3F]' : 'border-[#E2E8F0]';

  if (drive.supportsSatSmart) {
    return (
      <div className="space-y-3.5">
        <Suspense
          fallback={
            <div className={`h-[296px] rounded-2xl border p-4 ${cardCls}`}>
              <div
                className={`h-full w-full animate-pulse rounded-xl ${
                  darkMode ? 'bg-[#1E2638]' : 'bg-[#E2E8F0]'
                }`}
              />
            </div>
          }
        >
          <SmartHistoryChart
            history={drive.smartHistory}
            selectedMetric={selectedMetric}
            onSelectMetric={setSelectedMetric}
            darkMode={darkMode}
          />
        </Suspense>

        <div className={`rounded-2xl border p-4 ${cardCls}`}>
          <div className="flex items-center justify-between gap-2">
            <h3 className="text-[14px] font-semibold">SAT S.M.A.R.T. Attributes</h3>
            <span
              className={`font-mono text-[11px] font-semibold ${
                darkMode ? 'text-[#34D399]' : 'text-[#059669]'
              }`}
            >
              ATA_PT_16 OK
            </span>
          </div>
          <p className={`mt-0.5 text-[11px] ${mutedCls}`}>
            Tap a tracked attribute to plot its 6-month trend
          </p>

          <div className={`mt-3 divide-y overflow-hidden rounded-xl border ${dividerCls}`}>
            {drive.smartAttributes.map((attr) => {
              const linkedMetric = ATTR_ID_TO_METRIC[attr.id];
              const isSelected = linkedMetric === selectedMetric;
              const valueColor =
                attr.status === 'warn'
                  ? darkMode
                    ? 'text-[#FBBF24]'
                    : 'text-[#D97706]'
                  : darkMode
                    ? 'text-[#34D399]'
                    : 'text-[#059669]';

              const rowInner = (
                <>
                  <div className="min-w-0 text-left">
                    <div className="flex items-center gap-1.5">
                      <p className="truncate text-[12px] font-medium">{attr.name}</p>
                      {linkedMetric && (
                        <BarChart3
                          className={`h-3 w-3 shrink-0 ${
                            isSelected
                              ? darkMode
                                ? 'text-[#60A5FA]'
                                : 'text-[#2563EB]'
                              : mutedCls
                          }`}
                        />
                      )}
                    </div>
                    <p className={`mt-0.5 font-mono text-[10px] tabular-nums ${mutedCls}`}>
                      ID {attr.id} · Val {attr.value} / Thr {attr.threshold}
                    </p>
                  </div>
                  <span
                    className={`shrink-0 font-mono text-[12px] font-semibold tabular-nums ${valueColor}`}
                  >
                    {attr.raw}
                  </span>
                </>
              );

              if (linkedMetric) {
                return (
                  <button
                    key={attr.id}
                    type="button"
                    onClick={() => {
                      haptics.tap();
                      setSelectedMetric(linkedMetric);
                    }}
                    className={`flex min-h-[54px] w-full items-center justify-between gap-2 px-3.5 py-2 text-[12px] transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-[#3B82F6] ${
                      isSelected
                        ? darkMode
                          ? 'bg-[#1D283A]'
                          : 'bg-[#EFF6FF]'
                        : darkMode
                          ? 'hover:bg-white/5'
                          : 'hover:bg-[#F8FAFC]'
                    }`}
                  >
                    {rowInner}
                  </button>
                );
              }

              return (
                <div
                  key={attr.id}
                  className="flex min-h-[54px] items-center justify-between gap-2 px-3.5 py-2 text-[12px]"
                >
                  {rowInner}
                </div>
              );
            })}
          </div>
        </div>
      </div>
    );
  }

  return (
    <div className="space-y-3.5">
      <div className={`rounded-2xl border p-4 ${cardCls}`}>
        <div className="flex items-center justify-between gap-2">
          <h3 className="text-[14px] font-semibold">Flash Health Probe</h3>
          <span
            className={`font-mono text-[11px] font-semibold ${
              darkMode ? 'text-[#FBBF24]' : 'text-[#D97706]'
            }`}
          >
            SAT Unsupported
          </span>
        </div>

        <div className="mt-2.5 space-y-3">
          <p className={`text-[12px] leading-relaxed ${mutedCls}`}>
            Standard USB flash controller does not expose ATA S.M.A.R.T. registers. Showing
            non-destructive sequential read speed across drive zones.
          </p>

          {drive.flashZoneProfile.length > 0 && (
            <Suspense
              fallback={
                <div
                  className={`h-[196px] animate-pulse rounded-xl border p-3 ${
                    darkMode ? 'border-[#242D3F] bg-[#0E131D]' : 'border-[#E2E8F0] bg-[#F8FAFC]'
                  }`}
                />
              }
            >
              <FlashReadSpeedChart profile={drive.flashZoneProfile} darkMode={darkMode} />
            </Suspense>
          )}

          <div className="grid grid-cols-2 gap-2.5 font-mono tabular-nums">
            <div
              className={`rounded-xl border p-3 ${
                darkMode ? 'border-[#242D3F] bg-[#0E131D]' : 'border-[#E2E8F0] bg-[#F8FAFC]'
              }`}
            >
              <span className={`block text-[10px] ${mutedCls}`}>Avg Seq Read</span>
              <span className="mt-0.5 block text-[15px] font-bold">
                {(drive.nominalReadMbSec + ((benchRunCount % 3) - 1) * 1.4).toFixed(1)} MB/s
              </span>
            </div>
            <div
              className={`rounded-xl border p-3 ${
                darkMode ? 'border-[#242D3F] bg-[#0E131D]' : 'border-[#E2E8F0] bg-[#F8FAFC]'
              }`}
            >
              <span className={`block text-[10px] ${mutedCls}`}>Capacity Check</span>
              <span
                className={`mt-0.5 block text-[15px] font-bold ${
                  darkMode ? 'text-[#34D399]' : 'text-[#059669]'
                }`}
              >
                Genuine
              </span>
            </div>
          </div>

          <button
            type="button"
            onClick={() => {
              haptics.tap();
              setBenchRunCount((c) => c + 1);
            }}
            className="min-h-[44px] w-full rounded-xl bg-[#2563EB] px-4 text-[13px] font-semibold text-white transition-colors hover:bg-[#1D4ED8] active:scale-[0.98] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6]"
          >
            Re-run Flash Read Probe
          </button>

          {onSwitchToSmartDrive && (
            <button
              type="button"
              onClick={() => {
                haptics.tap();
                onSwitchToSmartDrive();
              }}
              className={`min-h-[44px] w-full rounded-xl border px-4 text-[12px] font-semibold transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#3B82F6] ${
                darkMode
                  ? 'border-[#242D3F] text-[#F8FAFC] hover:border-[#60A5FA]/60 hover:bg-white/5'
                  : 'border-[#DDE3EE] text-[#0F172A] hover:border-[#2563EB]/60 hover:bg-[#F8FAFC]'
              }`}
            >
              Switch to NVMe Enclosure for S.M.A.R.T. History
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
